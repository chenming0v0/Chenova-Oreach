// SPDX-License-Identifier: AGPL-3.0-only
namespace Chenova.Installer.UI;

using System;
using System.ComponentModel;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;
using Chenova.Installer.Core;
using Chenova.Installer.UI.ViewModels;

public partial class InstallerWindow : Window
{
    private readonly IInstallerController _controller;
    private readonly InstallerViewModel _viewModel;
    private bool _allowClose;
    private bool _released;
    private bool _hadModal;
    private IInputElement? _priorFocus;

    public InstallerWindow(IInstallerController controller, bool preview = false)
    {
        ArgumentNullException.ThrowIfNull(controller);
        _controller = preview && controller is not PreviewInstallerController ? new PreviewInstallerController() : controller;
        InitializeComponent();
        _viewModel = new InstallerViewModel(_controller, preview);
        DataContext = _viewModel;
        _controller.Changed += ControllerChanged;
        _viewModel.CloseRequested += CloseRequested;
        _viewModel.PropertyChanged += ViewModelChanged;
        Closed += (_, _) => ReleaseResources();
        Loaded += (_, _) => MoveFocus(new TraversalRequest(FocusNavigationDirection.First));
        AddHandler(TextBoxBase.TextChangedEvent, new TextChangedEventHandler(Log_TextChanged));
        _viewModel.Refresh();
    }

    private void ControllerChanged()
    {
        if (_released || Dispatcher.HasShutdownStarted) return;
        if (Dispatcher.CheckAccess()) RefreshFromController();
        else _ = Dispatcher.BeginInvoke(DispatcherPriority.DataBind, new Action(RefreshFromController));
    }

    private void RefreshFromController()
    {
        if (_released) return;
        _viewModel.Refresh();
    }

    private void ViewModelChanged(object? sender, PropertyChangedEventArgs args)
    {
        if (args.PropertyName != nameof(InstallerViewModel.HasModal)) return;
        if (_viewModel.HasModal && !_hadModal)
        {
            _priorFocus = Keyboard.FocusedElement;
            _ = Dispatcher.BeginInvoke(DispatcherPriority.Input, new Action(() =>
            {
                if (_released || !_viewModel.HasModal) return;
                ModalHost.MoveFocus(new TraversalRequest(FocusNavigationDirection.First));
            }));
        }
        else if (!_viewModel.HasModal && _hadModal && _priorFocus is not null)
        {
            Keyboard.Focus(_priorFocus);
        }
        _hadModal = _viewModel.HasModal;
    }

    private void Window_PreviewKeyDown(object sender, KeyEventArgs args)
    {
        if (args.Key == Key.System && args.SystemKey == Key.Space && !_viewModel.HasModal)
        {
            SystemCommands.ShowSystemMenu(this, PointToScreen(new Point(0, 52)));
            args.Handled = true;
        }
        else if (args.Key == Key.Escape)
        {
            if (_viewModel.HasModal) _viewModel.DismissModal();
            else _viewModel.RequestClose();
            args.Handled = true;
        }
    }

    private void Window_Closing(object? sender, CancelEventArgs args)
    {
        if (_allowClose) return;
        args.Cancel = true;
        _viewModel.RequestClose();
    }

    private void CloseRequested(object? sender, EventArgs args)
    {
        if (_released) return;
        _allowClose = true;
        Close();
    }

    private void Minimize_Click(object sender, RoutedEventArgs args) => WindowState = WindowState.Minimized;

    private void Titlebar_MouseLeftButtonDown(object sender, MouseButtonEventArgs args)
    {
        if (args.ChangedButton != MouseButton.Left || _viewModel.HasModal) return;
        var source = args.OriginalSource as DependencyObject;
        while (source is not null)
        {
            if (source is Button) return;
            source = VisualTreeHelper.GetParent(source);
        }
        DragMove();
    }

    private void Window_PreviewMouseMove(object sender, MouseEventArgs args) => SelectCreditFrom(args.OriginalSource);

    private void Window_PreviewGotKeyboardFocus(object sender, KeyboardFocusChangedEventArgs args) => SelectCreditFrom(args.NewFocus);

    private void SelectCreditFrom(object? source)
    {
        var element = source as DependencyObject;
        while (element is Visual)
        {
            if (element is Button button && ReferenceEquals(button.Command, _viewModel.SelectCreditCommand))
            {
                _viewModel.SelectCredit(button.CommandParameter?.ToString());
                return;
            }
            element = VisualTreeHelper.GetParent(element);
        }
    }

    private void Log_TextChanged(object sender, TextChangedEventArgs args)
    {
        if (args.OriginalSource is not TextBox { Tag: "execution-log" } log || log.IsKeyboardFocusWithin) return;
        _ = Dispatcher.BeginInvoke(DispatcherPriority.Background, new Action(() =>
        {
            if (!_released && !log.IsKeyboardFocusWithin) log.ScrollToEnd();
        }));
    }

    private void WindowSurface_SizeChanged(object sender, SizeChangedEventArgs args) =>
        WindowSurface.Clip = new RectangleGeometry(new Rect(args.NewSize), 18, 18);

    internal void PrepareExport(string scenario)
    {
        _viewModel.DismissModal();
        _viewModel.SelectPreviewPage(scenario);
        if (scenario == "license") _viewModel.SetPreviewModal("license");
        else if (scenario == "cancel") _viewModel.SetPreviewModal("cancel");
    }

    internal void ReleaseResources()
    {
        if (_released) return;
        _released = true;
        _controller.Changed -= ControllerChanged;
        _viewModel.CloseRequested -= CloseRequested;
        _viewModel.PropertyChanged -= ViewModelChanged;
        _viewModel.Dispose();
    }
}
