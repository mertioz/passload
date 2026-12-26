namespace Passload.Linux;

public partial class MainWindow
{
    private ReceiveClient? _receiver;
    private CancellationTokenSource? _receiveStop;
    private Task? _receiveTask;
    private Manifest? _incomingManifest;
    private string? _receiveMessageKey;

    private void ReceiveUrlChanged(object? sender, TextChangedEventArgs e)
    {
        if (_receiveTask is not null || IncomingCard is null || InspectButton is null) return;
        _incomingManifest = null;
        RefreshIncoming();
        _receiver?.Dispose();
        _receiver = null;
        InspectButton.IsEnabled = !string.IsNullOrWhiteSpace(ReceiveUrl.Text);
    }

    private async void InspectLink(object? sender, RoutedEventArgs e)
    {
        if (_receiveTask is not null) return;
        if (InternetSharing.IsLegacyLink(ReceiveUrl.Text ?? "", out var legacyLink))
        {
            try
            {
                var page = await _internet.LegacyReaderUriAsync(legacyLink!, _lifetime.Token);
                System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo(page.AbsoluteUri) { UseShellExecute = true });
                Notice(Locale.Text("LinkOpenedInBrowser"));
            }
            catch (Exception ex) { Notice(Friendly(ex), true); }
            return;
        }
        await ReceiveWork(async token =>
        {
            _incomingManifest = null;
            RefreshIncoming();
            _receiver?.Dispose();
            // A router may not loop connections to its public IP back to the originating PC.
            var address = ShareLinks.DirectAddress(ReceiveUrl.Text ?? "");
            var own = _sharing.Active.FirstOrDefault(s => s.Link.AbsoluteUri == address);
            var link = own is null ? address : new UriBuilder(own.Link)
                { Host = "127.0.0.1", Port = _sharing.LocalPort ?? _settings.Port }.Uri.AbsoluteUri;
            _receiver = new ReceiveClient(link);
            _incomingManifest = await _receiver.InspectAsync(token);
            RefreshIncoming();
            Notice(Locale.Text("SenderVerified", _incomingManifest.ExpiresAt.LocalDateTime.ToString("g", Locale.Current.Culture)));
        }, "ConnectingToSender");
    }

    private void RefreshIncoming()
    {
        var data = _incomingManifest;
        IncomingCard.IsVisible = data is not null;
        if (data is null) return;
        IncomingSummary.Text = Display.Count(data.Files.Length);
        ZipButton.IsVisible = data.Files.Length > 1;
        IncomingRows.Children.Clear();
        foreach (var file in data.Files)
            IncomingRows.Children.Add(MakeRow(file.Name, file.Size, Locale.Text("Download"), () => StartDownload(file)));
    }

    private void DownloadZip(object? sender, RoutedEventArgs e) => StartDownload(null);

    private async void StartDownload(FileItem? item)
    {
        if (_receiveTask is not null || _receiver is null) return;
        string target;
        try
        {
            var file = await StorageProvider.SaveFilePickerAsync(new()
            {
                Title = Locale.Text("SaveDownload"),
                SuggestedFileName = item is null ? "Passload.zip" : ReceiveClient.SuggestedName(item.Name),
                ShowOverwritePrompt = true
            });
            if (file?.TryGetLocalPath() is not string path) return;
            target = path;
        }
        catch (Exception ex) { Notice(Friendly(ex), true); return; }
        var overwrite = File.Exists(target);
        await ReceiveWork(async token =>
        {
            DownloadProgress.IsIndeterminate = item is null;
            var progress = new Progress<long>(received =>
            {
                DownloadText.Text = item is null ? Locale.Text("DownloadReceived", Display.Size(received)) : $"{Display.Size(received)} / {Display.Size(item.Size)}";
                if (item is { Size: > 0 }) DownloadProgress.Value = Math.Min(100, 100.0 * received / item.Size);
            });
            await _receiver.DownloadAsync(item, target, progress, token, overwrite);
            Notice(Locale.Text("DownloadSaved", target));
        }, "Downloading");
    }

    private async Task ReceiveWork(Func<CancellationToken, Task> work, string messageKey)
    {
        using var stop = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
        _receiveStop = stop;
        ReceiveUrl.IsEnabled = InspectButton.IsEnabled = IncomingCard.IsEnabled = false;
        _receiveMessageKey = messageKey;
        DownloadText.Text = Locale.Text(messageKey);
        DownloadPanel.IsVisible = true;
        DownloadProgress.IsIndeterminate = true;
        DownloadProgress.Value = 0;
        NoticeBox.IsVisible = false;
        try
        {
            _receiveTask = work(stop.Token);
            await _receiveTask;
        }
        catch (Exception ex)
        {
            if (!_closing) Notice(stop.IsCancellationRequested ? Locale.Text("ReceivingCanceled") : Friendly(ex), !stop.IsCancellationRequested);
        }
        finally
        {
            _receiveMessageKey = null;
            _receiveTask = null;
            _receiveStop = null;
            DownloadPanel.IsVisible = false;
            ReceiveUrl.IsEnabled = InspectButton.IsEnabled = IncomingCard.IsEnabled = true;
        }
    }

    private void CancelReceive(object? sender, RoutedEventArgs e) => _receiveStop?.Cancel();
}
