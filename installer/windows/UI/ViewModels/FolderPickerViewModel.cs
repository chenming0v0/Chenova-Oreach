// SPDX-License-Identifier: AGPL-3.0-only
namespace Chenova.Installer.UI.ViewModels;

using System;
using System.Collections.Generic;
using System.Linq;
using System.ComponentModel;
using System.IO;
using System.Runtime.CompilerServices;

public sealed class FolderPickerViewModel : INotifyPropertyChanged
{
    private readonly bool _preview;
    private string _root = "";
    private string _currentDirectory = "";
    private string _targetPath = "";
    private string _status = "";
    private FolderEntry? _selectedEntry;
    private IReadOnlyList<FolderEntry> _entries = [];

    public FolderPickerViewModel(bool preview)
    {
        _preview = preview;
        Roots = preview ? [@"C:\", @"D:\", @"E:\"] : DriveInfo.GetDrives()
            .Where(drive => drive.IsReady).Select(drive => drive.RootDirectory.FullName).ToArray();
        SelectRootCommand = new RelayCommand(value => SelectedRoot = value?.ToString() ?? "");
        OpenSelectedCommand = new RelayCommand(_ => OpenSelected(), _ => SelectedEntry is not null);
        UpCommand = new RelayCommand(_ => GoUp(), _ => !string.IsNullOrEmpty(_currentDirectory) && Directory.GetParent(_currentDirectory) is not null);
    }

    public event PropertyChangedEventHandler? PropertyChanged;
    public IReadOnlyList<string> Roots { get; }
    public IReadOnlyList<FolderEntry> Entries { get => _entries; private set { _entries = value; Changed(); } }
    public RelayCommand OpenSelectedCommand { get; }
    public RelayCommand SelectRootCommand { get; }
    public RelayCommand UpCommand { get; }
    public string CurrentDirectory => _currentDirectory;
    public string Status => _status;
    public string TargetPath { get => _targetPath; set { if (_targetPath == value) return; _targetPath = value; Changed(); } }
    public string SelectedRoot
    {
        get => _root;
        set
        {
            if (_root == value || string.IsNullOrWhiteSpace(value)) return;
            _root = value;
            Changed();
            LoadDirectory(value);
        }
    }
    public FolderEntry? SelectedEntry
    {
        get => _selectedEntry;
        set
        {
            if (_selectedEntry == value) return;
            _selectedEntry = value;
            if (value is not null) TargetPath = AppendProductFolder(value.FullPath);
            Changed();
            OpenSelectedCommand.Refresh();
        }
    }

    public void Reset(string targetPath)
    {
        TargetPath = targetPath;
        var parent = Path.GetDirectoryName(targetPath);
        if (string.IsNullOrWhiteSpace(parent)) parent = Path.GetPathRoot(targetPath);
        if (string.IsNullOrWhiteSpace(parent)) parent = Roots.FirstOrDefault() ?? @"C:\";
        _root = Path.GetPathRoot(parent) ?? @"C:\";
        Changed(nameof(SelectedRoot));
        LoadDirectory(parent);
        TargetPath = targetPath;
    }

    private void LoadDirectory(string directory)
    {
        _currentDirectory = directory;
        _selectedEntry = null;
        _status = "";
        try
        {
            Entries = _preview
                ? PreviewEntries(directory)
                : Directory.EnumerateDirectories(directory).OrderBy(Path.GetFileName, StringComparer.CurrentCultureIgnoreCase)
                    .Select(path => new FolderEntry(Path.GetFileName(path), path)).ToArray();
        }
        catch (Exception exception) when (exception is IOException or UnauthorizedAccessException)
        {
            Entries = [];
            _status = "无法读取此文件夹，请选择其他目录或直接输入目标路径。";
        }
        TargetPath = AppendProductFolder(directory);
        Changed(nameof(CurrentDirectory));
        Changed(nameof(SelectedEntry));
        Changed(nameof(Status));
        OpenSelectedCommand.Refresh();
        UpCommand.Refresh();
    }

    private void OpenSelected()
    {
        if (SelectedEntry is not null) LoadDirectory(SelectedEntry.FullPath);
    }

    private void GoUp()
    {
        var parent = Directory.GetParent(_currentDirectory);
        if (parent is not null) LoadDirectory(parent.FullName);
    }

    private static string AppendProductFolder(string path) =>
        string.Equals(Path.GetFileName(path.TrimEnd(Path.DirectorySeparatorChar)), "ChenXi Remote", StringComparison.OrdinalIgnoreCase)
            ? path : Path.Combine(path, "ChenXi Remote");

    private static FolderEntry[] PreviewEntries(string directory)
    {
        var root = Path.GetPathRoot(directory) ?? @"C:\";
        string[] folders = root.StartsWith("C", StringComparison.OrdinalIgnoreCase)
            ? ["Program Files", "Program Files (x86)", "Users"] : ["Software", "Apps", "Tools"];
        return folders.Select(name => new FolderEntry(name, Path.Combine(root, name))).ToArray();
    }

    private void Changed([CallerMemberName] string? property = null) =>
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(property));
}

public sealed record FolderEntry(string Label, string FullPath);
