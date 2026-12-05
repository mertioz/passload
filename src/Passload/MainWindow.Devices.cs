using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Passload.Core;

namespace Passload;

public partial class MainWindow
{
    private readonly DeviceInbox _devices;
    private Window? _devicePopup;
    private DeviceDelivery? _lastDelivery;
    private bool _authorizingDevices;
    private bool _updatingStartup;

    private async void PairPhone(object sender, RoutedEventArgs e)
    {
        if (_authorizingDevices) return;
        _authorizingDevices = true;
        PairButton.IsEnabled = false;
        var permissionNeeded = false;
        try
        {
            try { await Firewall.EnsureLocalDevicesAsync(_lifetime.Token); }
            catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or InvalidOperationException) { permissionNeeded = true; }
            if (_closing) return;
            _devices.Invite();
            if (permissionNeeded) Notice(Locale.Text("DeviceFirewallHint"), true);
        }
        catch (Exception ex) { if (!_closing) Notice(Friendly(ex), true); }
        finally
        {
            _authorizingDevices = false;
            if (!_closing) RenderDevices();
        }
    }

    private void OnDevicesChanged() => Dispatcher.BeginInvoke(new Action(async () =>
    {
        if (_closing) return;
        if (DevicesPage.Visibility == Visibility.Visible) RenderDevices();
        RefreshLinks();
        await ApplyDeviceStartupAsync();
    }));

    private async void ToggleDeviceStartup(object sender, RoutedEventArgs e)
    {
        try
        {
            var settings = _settings with { DeviceStartup = DeviceStartupToggle.IsChecked == true };
            settings.Write();
            _settings = settings;
            await ApplyDeviceStartupAsync();
        }
        catch (Exception ex)
        {
            DeviceStartupToggle.IsChecked = _settings.DeviceStartup != false;
            Notice(Friendly(ex), true);
        }
    }

    private async Task ApplyDeviceStartupAsync()
    {
        if (_updatingStartup) return;
        _updatingStartup = true;
        DeviceStartupToggle.IsEnabled = false;
        try { await DeviceStartup.SetAsync(_settings.DeviceStartup != false && _devices.Devices.Count > 0); }
        catch (Exception ex) { if (!_closing) Notice(Friendly(ex), true); }
        finally { _updatingStartup = false; DeviceStartupToggle.IsEnabled = true; }
    }

    private void RenderDevices()
    {
        DeviceCards.Children.Clear();
        var linked = _devices.Devices;
        PairButton.IsEnabled = !_authorizingDevices && linked.Count < DeviceInbox.DeviceLimit;
        if (_devices.Invitation is { } invitation)
        {
            var content = new StackPanel { HorizontalAlignment = HorizontalAlignment.Center };
            using var png = new MemoryStream(DeviceQr.Png(invitation.Code));
            var image = new BitmapImage();
            image.BeginInit();
            image.CacheOption = BitmapCacheOption.OnLoad;
            image.StreamSource = png;
            image.EndInit();
            image.Freeze();
            content.Children.Add(new Image { Width = 145, Height = 145, Source = image });
            var groups = string.Join(" ", Enumerable.Range(0, 4).Select(index => invitation.Code.Substring(index * 4, 4)));
            var code = new TextBox { Text = groups, FontFamily = new FontFamily("Consolas"), FontSize = 19, IsReadOnly = true,
                HorizontalContentAlignment = HorizontalAlignment.Center, BorderThickness = new Thickness(0) };
            code.GotKeyboardFocus += (_, _) => code.SelectAll();
            System.Windows.Automation.AutomationProperties.SetName(code, Locale.Text("PairCode"));
            content.Children.Add(code);
            content.Children.Add(new TextBlock { Text = Locale.Text("PairExpires", invitation.ExpiresAt.LocalDateTime.ToString("t", Locale.Current.Culture)),
                Style = (Style)FindResource("Hint"), HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 5, 0, 0) });
            DeviceCards.Children.Add(Card(content));
        }
        foreach (var device in linked)
        {
            var row = new DockPanel();
            var actions = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(8, 0, 0, 0) };
            var rename = new Button { Content = Locale.Text("RenameDevice"), Margin = new Thickness(0, 0, 6, 0) };
            rename.Click += (_, _) => RenameDevice(device);
            var forget = new Button { Content = Locale.Text("ForgetDevice") };
            forget.Click += (_, _) =>
            {
                if (MessageBox.Show(this, Locale.Text("ForgetDeviceConfirm", device.Name), Locale.Text("ForgetDevice"), MessageBoxButton.YesNo,
                    MessageBoxImage.Question, MessageBoxResult.No) != MessageBoxResult.Yes) return;
                try { _devices.Forget(device.Id); }
                catch (Exception ex) { Notice(Friendly(ex), true); }
            };
            actions.Children.Add(rename);
            actions.Children.Add(forget);
            DockPanel.SetDock(actions, Dock.Right);
            row.Children.Add(actions);
            row.Children.Add(new TextBlock { Text = device.Name, Style = (Style)FindResource("SectionTitle"), TextTrimming = TextTrimming.CharacterEllipsis });
            DeviceCards.Children.Add(Card(row));
        }
        LastDelivery.Children.Clear();
        if (_lastDelivery is { } delivery) LastDelivery.Children.Add(Card(DeliveryContent(delivery)));
    }

    private void RenameDevice(LinkedDevice device)
    {
        var title = Locale.Text("RenameDevice");
        var name = new TextBox { Text = device.Name, MaxLength = DeviceInbox.DeviceNameLimit };
        System.Windows.Automation.AutomationProperties.SetName(name, Locale.Text("DeviceName"));
        var save = new Button { Content = Locale.Text("Save"), Style = (Style)FindResource("Primary"), IsDefault = true, MinWidth = 105 };
        var cancel = new Button { Content = Locale.Text("Cancel"), IsCancel = true, Margin = new Thickness(0, 0, 8, 0) };
        var actions = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right, Margin = new Thickness(0, 16, 0, 0) };
        actions.Children.Add(cancel);
        actions.Children.Add(save);
        var fields = new StackPanel { Margin = new Thickness(20) };
        fields.Children.Add(name);
        fields.Children.Add(actions);
        var dialog = new Window
        {
            Owner = this, Title = title, FontFamily = FontFamily, Content = fields, Width = 380,
            SizeToContent = SizeToContent.Height, ResizeMode = ResizeMode.NoResize,
            WindowStartupLocation = WindowStartupLocation.CenterOwner, ShowInTaskbar = false
        };
        name.TextChanged += (_, _) => save.IsEnabled = !string.IsNullOrWhiteSpace(name.Text);
        save.Click += (_, _) =>
        {
            try { _devices.Rename(device.Id, name.Text); dialog.DialogResult = true; }
            catch (Exception ex) { MessageBox.Show(dialog, Friendly(ex), title, MessageBoxButton.OK, MessageBoxImage.Error); }
        };
        dialog.Loaded += (_, _) => { name.Focus(); name.SelectAll(); };
        _dialogOpen = true;
        try { dialog.ShowDialog(); }
        finally { _dialogOpen = false; }
    }

    private void OnDeviceDelivery(DeviceDelivery delivery) => Dispatcher.BeginInvoke(new Action(() =>
    {
        if (_closing) return;
        _lastDelivery = delivery;
        if (DevicesPage.Visibility == Visibility.Visible) RenderDevices();
        _devicePopup?.Close();
        var work = SystemParameters.WorkArea;
        var popup = new Window
        {
            Title = Locale.Text("DeviceReceived", delivery.DeviceName), Width = 340, SizeToContent = SizeToContent.Height,
            WindowStyle = WindowStyle.None, ResizeMode = ResizeMode.NoResize, ShowInTaskbar = false, Topmost = true,
            ShowActivated = false, Left = Math.Max(work.Left, work.Right - 355), FontFamily = FontFamily, FontSize = FontSize
        };
        var box = Card(DeliveryContent(delivery, popup.Close));
        box.Margin = new Thickness(0);
        box.SetResourceReference(Border.BackgroundProperty, "Panel");
        popup.Content = box;
        var dismiss = new DispatcherTimer { Interval = TimeSpan.FromSeconds(18) };
        dismiss.Tick += (_, _) => popup.Close();
        popup.Closed += (_, _) => { dismiss.Stop(); if (_devicePopup == popup) _devicePopup = null; };
        popup.Loaded += (_, _) =>
        {
            popup.Top = Math.Max(work.Top, work.Bottom - popup.ActualHeight - 14);
            dismiss.Start();
        };
        _devicePopup = popup;
        popup.Show();
    }));

    private StackPanel DeliveryContent(DeviceDelivery delivery, Action? dismiss = null)
    {
        var body = new StackPanel();
        var header = new DockPanel();
        if (dismiss is not null)
        {
            var label = Locale.Text("DismissMessage");
            var close = new Button { Content = "×", ToolTip = label, Style = (Style)FindResource("TextAction"),
                FontSize = 17, MinWidth = 24, Margin = new Thickness(8, -2, -4, 0) };
            System.Windows.Automation.AutomationProperties.SetName(close, label);
            close.Click += (_, _) => dismiss();
            DockPanel.SetDock(close, Dock.Right);
            header.Children.Add(close);
        }
        header.Children.Add(new TextBlock { Text = Locale.Text("DeviceReceived", delivery.DeviceName), Style = (Style)FindResource("SectionTitle"),
            TextTrimming = TextTrimming.CharacterEllipsis });
        body.Children.Add(header);
        if (delivery.Text is { } text)
            body.Children.Add(new TextBlock { Text = text.Length <= 240 ? text : text[..240] + "…", TextWrapping = TextWrapping.Wrap,
                MaxHeight = 75, Margin = new Thickness(0, 6, 0, 0) });
        else body.Children.Add(new TextBlock { Text = Path.GetFileName(delivery.Paths[0]), TextTrimming = TextTrimming.CharacterEllipsis });
        var buttons = new WrapPanel { Margin = new Thickness(0, 10, 0, 0) };
        Button ActionButton(string key, Action action)
        {
            var button = new Button { Content = Locale.Text(key), Margin = new Thickness(0, 0, 5, 4) };
            button.Click += (_, _) => { try { action(); } catch (Exception ex) { Notice(Friendly(ex), true); } };
            return button;
        }
        if (delivery.Text is { } value)
        {
            buttons.Children.Add(ActionButton("Copy", () => { if (Copy(value)) _devicePopup?.Close(); }));
            if (Uri.TryCreate(value.Trim(), UriKind.Absolute, out var link) && link.Scheme is "https" or "http")
                buttons.Children.Add(ActionButton("OpenLink", () => Process.Start(new ProcessStartInfo(link.AbsoluteUri) { UseShellExecute = true })));
        }
        buttons.Children.Add(ActionButton("OpenDeviceItem", () =>
        {
            Process.Start(new ProcessStartInfo(delivery.Paths[0]) { UseShellExecute = true });
            dismiss?.Invoke();
        }));
        body.Children.Add(buttons);
        return body;
    }
}
