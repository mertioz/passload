namespace Passload.Linux;

public partial class MainWindow
{
    private readonly Dictionary<Guid, Button> _downloadCounters = new();
    private long _downloadRevision = -1;

    private void RefreshDownloadCounters(bool force = false)
    {
        var revision = _history.Revision;
        if (!force && revision == _downloadRevision) return;
        _downloadRevision = revision;
        if (_downloadCounters.Count == 0) return;
        var counts = _history.Recent().ToLookup(record => record.ShareId);
        foreach (var (id, button) in _downloadCounters)
        {
            var files = counts[id];
            var text = CountDownloads(files);
            button.Content = text;
            AutomationProperties.SetName(button, Locale.Text("DownloadDetails") + " · " + text);
        }
    }

    private void OpenDownloadHistory(object? sender, RoutedEventArgs e) => ShowDownloads(null);

    private void ShowDownloads(Share? share)
    {
        ShowJournal(share);
    }

    private static string CountDownloads(IEnumerable<DownloadRecord> source)
    {
        var records = source.ToArray();
        var unique = records.Where(item => item.Address is not null).Select(item => item.Address).Distinct().Count();
        var count = Locale.Text(records.Length == 1 ? "DownloadCountOne" : "DownloadCountMany", records.Length);
        if (unique != 0) count += " · " + Locale.Text(unique == 1 ? "UniqueIpOne" : "UniqueIpMany", unique);
        var unknown = records.Count(item => item.Address is null);
        if (unknown != 0) count += " · " + Locale.Text("UnknownIpCount", unknown);
        return count;
    }

    private sealed record DownloadRow(string Share, string File, string Date, string Ip, string Mode);
}
