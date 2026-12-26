using Avalonia.VisualTree;
using Avalonia.Media.Imaging;

namespace Passload.Linux;

public partial class MainWindow
{
    private ShareDetails? _draftDetails;
    private Window? _devicePopup;
    private DeviceDelivery? _lastDelivery;

    private static Button ActionButton(string key, Action action, bool primary = false)
    {
        var b = new Button { Content = Locale.Text(key) };
        if (primary) b.Classes.Add("Primary");
        b.Click += (_, _) => action();
        return b;
    }

    private static TextBlock Label(string text, string style = "Hint") =>
        new() { Text = text, Classes = { style }, TextWrapping = TextWrapping.Wrap };

    private static StackPanel Row(params Control[] items)
    {
        var p = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 7 };
        foreach (var item in items) p.Children.Add(item);
        return p;
    }

    private Window Dialog(string key, Control content, double width = 446) => new()
    {
        Title = Locale.Text(key), Content = content, Width = width, Padding = new Thickness(22),
        SizeToContent = SizeToContent.Height, CanResize = false, ShowInTaskbar = false, Icon = Icon,
        WindowStartupLocation = WindowStartupLocation.CenterOwner
    };

    private async Task<bool> Confirm(string key, string message)
    {
        var box = new StackPanel { Spacing = 20, Children = { Label(message, "SectionTitle") } };
        var dialog = Dialog(key, box);
        box.Children.Add(Row(ActionButton("Cancel", () => dialog.Close(false)), ActionButton(key, () => dialog.Close(true), true)));
        return await dialog.ShowDialog<bool>(this);
    }

    private void SetDraftDetails(ShareDetails? details)
    {
        _draftDetails = details;
        ToolTip.SetTip(DraftDetailsButton, details?.Title);
    }

    private async void EditDraftDetails(object? sender, RoutedEventArgs e)
    {
        var name = _draft.Count == 0 ? null : Share.DefaultNameFor(_draft.Values.First().Name, _draft.Count);
        if (await Details("ShareDetails", _draftDetails, name) is { } details) SetDraftDetails(details);
    }

    private async void EditShareDetails(Share share)
    {
        if (await Details("EditLink", share.Details, share.DefaultName) is not { } details) return;
        if (!share.Active) { Notice(Locale.Text("LinkExpired"), true); return; }
        share.UpdateDetails(details.Title, details.Description);
        _lastLinks = null;
        RefreshLinks();
        Notice(Locale.Text("LinkUpdated"));
    }

    private Task<ShareDetails?> Details(string key, ShareDetails? saved, string? defaultName)
    {
        var title = new TextBox { Text = saved?.Title, Watermark = defaultName, MaxLength = Share.MaxTitleLength };
        var description = new TextBox { Text = saved?.Description, MaxLength = Share.MaxDescriptionLength,
            AcceptsReturn = true, TextWrapping = TextWrapping.Wrap, Height = 111 };
        var error = Label("");
        var box = new StackPanel { Spacing = 9, Children = { Label(Locale.Text("LinkName")), title,
            Label(Locale.Text("Description")), description, error } };
        var dialog = Dialog(key, box);
        var buttons = Row(ActionButton("Cancel", dialog.Close), ActionButton("Save", () =>
        {
            try { dialog.Close(new ShareDetails(title.Text, description.Text)); }
            catch (ArgumentException ex) { error.Text = ex.Message; }
        }, true));
        buttons.HorizontalAlignment = HorizontalAlignment.Right;
        box.Children.Add(buttons);
        dialog.Opened += (_, _) => title.Focus();
        return dialog.ShowDialog<ShareDetails?>(this);
    }

    private void PairPhone(object? sender, RoutedEventArgs e)
    {
        try { _devices.Invite(); }
        catch (Exception ex) { Notice(Friendly(ex), true); }
    }

    private void OnDevicesChanged() => Dispatcher.UIThread.Post(() =>
    {
        if (_closing) return;
        if (DevicesPage.IsVisible) RenderDevices();
        RefreshLinks();
        ApplyDeviceStartup();
    });

    private void ToggleDeviceStartup(object? sender, RoutedEventArgs e)
    {
        try
        {
            var next = _settings with { DeviceStartup = DeviceStartupToggle.IsChecked == true };
            next.Write();
            _settings = next;
            ApplyDeviceStartup();
        }
        catch (Exception ex) { DeviceStartupToggle.IsChecked = _settings.DeviceStartup; Notice(Friendly(ex), true); }
    }

    private void RenderDevices()
    {
        foreach (var image in DeviceCards.GetVisualDescendants().OfType<Image>())
            (image.Source as Bitmap)?.Dispose();
        DeviceCards.Children.Clear();
        PairButton.IsEnabled = _devices.Devices.Count < DeviceInbox.DeviceLimit;
        if (_devices.Invitation is { } invitation)
        {
            using var png = new MemoryStream(DeviceQr.Png(invitation.Code));
            var groups = string.Join(" ", Enumerable.Range(0, 4).Select(i => invitation.Code.Substring(4 * i, 4)));
            var code = new TextBox { Text = groups, FontFamily = new FontFamily("monospace"), FontSize = 19,
                IsReadOnly = true, BorderThickness = default, HorizontalContentAlignment = HorizontalAlignment.Center };
            code.GotFocus += (_, _) => code.SelectAll();
            var expires = Label(Locale.Text("PairExpires", invitation.ExpiresAt.LocalDateTime.ToString("t", Locale.Current.Culture)));
            expires.HorizontalAlignment = HorizontalAlignment.Center;
            DeviceCards.Children.Add(Card(new StackPanel { HorizontalAlignment = HorizontalAlignment.Center,
                Children = { new Image { Width = 165, Height = 165, Source = new Bitmap(png) }, code, expires } }));
        }
        foreach (var device in _devices.Devices)
        {
            var actions = Row(ActionButton("RenameDevice", () => RenameDevice(device)),
                ActionButton("ForgetDevice", async () =>
                {
                    if (!await Confirm("ForgetDevice", Locale.Text("ForgetDeviceConfirm", device.Name))) return;
                    try { _devices.Forget(device.Id); }
                    catch (Exception ex) { Notice(Friendly(ex), true); }
                }));
            DockPanel.SetDock(actions, Dock.Right);
            DeviceCards.Children.Add(Card(new DockPanel { Children = { actions, Label(device.Name, "SectionTitle") } }));
        }
        LastDelivery.Children.Clear();
        if (_lastDelivery is { } delivery) LastDelivery.Children.Add(Card(DeliveryContent(delivery)));
    }

    private async void RenameDevice(LinkedDevice device)
    {
        var name = new TextBox { MaxLength = DeviceInbox.DeviceNameLimit, Text = device.Name };
        var box = new StackPanel { Spacing = 12, Children = { name } };
        var dialog = Dialog("RenameDevice", box, 380);
        var save = ActionButton("Save", () => dialog.Close(true), true);
        name.TextChanged += (_, _) => save.IsEnabled = !string.IsNullOrWhiteSpace(name.Text);
        box.Children.Add(Row(ActionButton("Cancel", dialog.Close), save));
        dialog.Opened += (_, _) => { name.Focus(); name.SelectAll(); };
        if (!await dialog.ShowDialog<bool>(this)) return;
        try { _devices.Rename(device.Id, name.Text!); }
        catch (Exception ex) { Notice(Friendly(ex), true); }
    }

    private void OnDeviceDelivery(DeviceDelivery delivery) => Dispatcher.UIThread.Post(() =>
    {
        if (_closing) return;
        _lastDelivery = delivery;
        if (DevicesPage.IsVisible) RenderDevices();
        _devicePopup?.Close();
        var popup = Dialog("Devices", DeliveryContent(delivery), 380);
        _devicePopup = popup;
        popup.Topmost = true;
        popup.ShowActivated = false;
        popup.WindowStartupLocation = WindowStartupLocation.CenterScreen;
        popup.Show();
        var area = Screens.ScreenFromWindow(popup)?.WorkingArea;
        if (area is { } screen)
            popup.Position = new PixelPoint(screen.Right - (int)(popup.Bounds.Width * popup.RenderScaling) - 16,
                screen.Bottom - (int)(popup.Bounds.Height * popup.RenderScaling) - 16);
        DispatcherTimer.RunOnce(() => { if (popup.IsVisible) popup.Close(); }, TimeSpan.FromSeconds(18));
    });

    private Control DeliveryContent(DeviceDelivery delivery)
    {
        var actions = new WrapPanel();
        void Open(string value)
        {
            try { Process.Start(new ProcessStartInfo("xdg-open") { ArgumentList = { value } }); }
            catch (Exception ex) { Notice(Friendly(ex), true); }
        }
        if (delivery.Text is { } text)
        {
            actions.Children.Add(ActionButton("Copy", async () => await Copy(text)));
            if (Uri.TryCreate(text.Trim(), UriKind.Absolute, out var link) && link.Scheme is "http" or "https")
                actions.Children.Add(ActionButton("OpenLink", () => Open(link.AbsoluteUri)));
        }
        actions.Children.Add(ActionButton("OpenDeviceItem", () => Open(delivery.Paths[0])));
        return new StackPanel { Spacing = 10, Children = {
            Label(Locale.Text("DeviceReceived", delivery.DeviceName), "SectionTitle"),
            Label(delivery.Text is { Length: > 240 } t ? t[..240] + "…" : delivery.Text ?? Path.GetFileName(delivery.Paths[0])), actions } };
    }

    private async void ShowJournal(Share? share)
    {
        var counts = Label("");
        var entries = new ListBox { Height = 340 };
        Grid MakeRow(params string[] values)
        {
            var grid = new Grid { ColumnDefinitions = new ColumnDefinitions("*,*,140,*,100"), ColumnSpacing = 8 };
            for (int i = 0; i < values.Length; i++)
            {
                var cell = new TextBlock { Text = values[i], TextTrimming = TextTrimming.CharacterEllipsis };
                ToolTip.SetTip(cell, values[i]);
                Grid.SetColumn(cell, i);
                grid.Children.Add(cell);
            }
            return grid;
        }
        var header = MakeRow(Locale.Text("Share"), Locale.Text("File"), Locale.Text("Date"),
            Locale.Text("IpAddress"), Locale.Text("Transfer"));
        var content = new StackPanel { Spacing = 12, Children = { Label(share?.Name ?? Locale.Text("DownloadHistory"), "SectionTitle"),
            counts, header, entries, Label(Locale.Text("DownloadHistoryHint") + (_history.PersistenceUnavailable ? " " + Locale.Text("DownloadHistoryMemory") : "")) } };
        var dialog = Dialog("Downloads", content, 850);
        long revision = -1;
        void Load()
        {
            if (_history.Revision == revision) return;
            revision = _history.Revision;
            var rows = _history.Recent().Where(d => share == null || d.ShareId == share.HistoryId).ToArray();
            counts.Text = CountDownloads(rows);
            entries.ItemsSource = rows.Select(d => MakeRow(d.ShareName, d.FileName,
                d.At.LocalDateTime.ToString("g", Locale.Current.Culture), d.Address ?? Locale.Text("Unavailable"),
                d.Transport switch { DownloadTransport.WebRtc => "WebRTC", DownloadTransport.Https => "HTTPS", _ => Locale.Text("EncryptedRelay") }));
        }
        Load();
        var timer = new DispatcherTimer(TimeSpan.FromSeconds(2), DispatcherPriority.Background, (_, _) => Load());
        try { await dialog.ShowDialog(this); }
        finally { timer.Stop(); }
    }
}
