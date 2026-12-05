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
            var button = new Button { Content = Locale.Text("ForgetDevice"), Margin = new Thickness(8, 0, 0, 0) };
            DockPanel.SetDock(button, Dock.Right);
            button.Click += (_, _) =>
            {
                if (MessageBox.Show(this, Locale.Text("ForgetDeviceConfirm", device.Name), Locale.Text("ForgetDevice"), MessageBoxButton.YesNo,
                    MessageBoxImage.Question, MessageBoxResult.No) != MessageBoxResult.Yes) return;
                try { _devices.Forget(device.Id); }
                catch (Exception ex) { Notice(Friendly(ex), true); }
            };
            row.Children.Add(button);
            row.Children.Add(new TextBlock { Text = device.Name, Style = (Style)FindResource("SectionTitle"), TextTrimming = TextTrimming.CharacterEllipsis });
            DeviceCards.Children.Add(Card(row));
        }
        LastDelivery.Children.Clear();
        if (_lastDelivery is { } delivery) LastDelivery.Children.Add(Card(DeliveryContent(delivery)));
    }

    private void OnDeviceDelivery(DeviceDelivery delivery) => Dispatcher.BeginInvoke(new Action(() =>
    {
        if (_closing) return;
        _lastDelivery = delivery;
        if (DevicesPage.Visibility == Visibility.Visible) RenderDevices();
        _devicePopup?.Close();
        var box = Card(DeliveryContent(delivery));
        box.Margin = new Thickness(0);
        box.SetResourceReference(Border.BackgroundProperty, "Panel");
        var work = SystemParameters.WorkArea;
        var popup = new Window
        {
            Title = Locale.Text("DeviceReceived", delivery.DeviceName), Width = 340, SizeToContent = SizeToContent.Height,
            WindowStyle = WindowStyle.None, ResizeMode = ResizeMode.NoResize, ShowInTaskbar = false, Topmost = true,
            ShowActivated = false, Left = Math.Max(work.Left, work.Right - 355), FontFamily = FontFamily, FontSize = FontSize, Content = box
        };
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

    private StackPanel DeliveryContent(DeviceDelivery delivery)
    {
        var body = new StackPanel();
        body.Children.Add(new TextBlock { Text = Locale.Text("DeviceReceived", delivery.DeviceName), Style = (Style)FindResource("SectionTitle"),
            TextTrimming = TextTrimming.CharacterEllipsis });
        if (delivery.Text is { } text)
            body.Children.Add(new TextBlock { Text = text.Length <= 240 ? text : text[..240] + "…", TextWrapping = TextWrapping.Wrap,
                MaxHeight = 75, Margin = new Thickness(0, 6, 0, 0) });
        else body.Children.Add(new TextBlock { Text = Path.GetFileName(delivery.Paths[0]), TextTrimming = TextTrimming.CharacterEllipsis });
        var buttons = new WrapPanel { Margin = new Thickness(0, 10, 0, 0) };
        var folder = Directory.Exists(delivery.Paths[0]) ? delivery.Paths[0] : Path.GetDirectoryName(delivery.Paths[0])!;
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
        buttons.Children.Add(ActionButton("DeviceShowFolder", () => Process.Start(new ProcessStartInfo(folder) { UseShellExecute = true })));
        body.Children.Add(buttons);
        return body;
    }
}
