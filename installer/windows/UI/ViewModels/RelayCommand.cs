// SPDX-License-Identifier: AGPL-3.0-only
namespace Chenova.Installer.UI.ViewModels;

using System;
using System.Windows.Input;

public sealed class RelayCommand(Action<object?> execute, Predicate<object?>? canExecute = null) : ICommand
{
    public event EventHandler? CanExecuteChanged
    {
        add => CommandManager.RequerySuggested += value;
        remove => CommandManager.RequerySuggested -= value;
    }

    public bool CanExecute(object? parameter) => canExecute?.Invoke(parameter) ?? true;

    public void Execute(object? parameter) => execute(parameter);

    public void Refresh() => CommandManager.InvalidateRequerySuggested();
}
