using System.Globalization;
using System.Text;

namespace Passload.Core;

internal static class DeviceFiles
{
    private sealed record Manifest(string? Text, string[]? Files);
    private static readonly HashSet<string> ShortcutExtensions = new(StringComparer.OrdinalIgnoreCase)
        { ".lnk", ".url", ".scf", ".website", ".library-ms", ".search-ms", ".searchConnector-ms", ".desktop", ".webloc", ".inetloc", ".appref-ms" };

    public static async Task<DeviceDelivery> ReceiveAsync(string desktop, string name, bool local, Stream stream, byte[] key,
        CancellationToken token)
    {
        var manifest = DeviceWire.FromJson<Manifest>(await DeviceWire.ReadAsync(stream, key, 0, DeviceWire.FrameSize, token));
        var files = manifest.Files ?? [];
        var text = string.IsNullOrWhiteSpace(manifest.Text) ? null : manifest.Text;
        if (files.Length > DeviceWire.MaxFiles || text is { Length: > DeviceWire.MaxTextLength } || (text is null && files.Length == 0))
            throw new InvalidDataException();

        Directory.CreateDirectory(desktop);
        var stage = Path.Combine(desktop, ".passload-" + DeviceWire.Id());
        var staged = new List<string>(files.Length + 1);
        if (OperatingSystem.IsWindows()) Directory.CreateDirectory(stage);
        else Directory.CreateDirectory(stage, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
        try
        {
            if (OperatingSystem.IsWindows()) File.SetAttributes(stage, FileAttributes.Hidden);
            var occupied = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            var sequence = 1;
            foreach (var original in files)
            {
                var safeName = FileName(original);
                var filename = safeName;
                var number = 1;
                while (!occupied.Add(filename)) filename = WithSuffix(safeName, $" ({++number})");
                var path = Path.Combine(stage, filename);
                staged.Add(path);
                await using (var output = new FileStream(path, FileMode.CreateNew, FileAccess.Write, FileShare.None, 64 * 1024, true))
                {
                    while (true)
                    {
                        if (sequence == int.MaxValue) throw new InvalidDataException();
                        var block = await DeviceWire.ReadAsync(stream, key, sequence++, DeviceWire.FrameSize, token);
                        if (block.Length == 0) break;
                        await output.WriteAsync(block, token);
                    }
                }
                MarkDownloaded(path);
            }
            if (text is not null)
            {
                var message = "Passload.txt";
                var number = 1;
                while (!occupied.Add(message)) message = WithSuffix("Passload.txt", $" ({++number})");
                var path = Path.Combine(stage, message);
                staged.Add(path);
                await File.WriteAllTextAsync(path, text, new UTF8Encoding(false), token);
            }
            if (!local)
            {
                using var finish = CancellationTokenSource.CreateLinkedTokenSource(token);
                finish.CancelAfter(TimeSpan.FromSeconds(45));
                if (await stream.ReadAsync(new byte[1], finish.Token) != 0) throw new InvalidDataException();
            }
            token.ThrowIfCancellationRequested();

            var date = DateTime.Now.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
            if (staged.Count == 1)
            {
                var filename = WithSuffix(Path.GetFileName(staged[0]), $" - {date}");
                var path = Publish(staged[0], desktop, filename, false);
                return new DeviceDelivery(name, text, [path], local);
            }
            if (OperatingSystem.IsWindows()) File.SetAttributes(stage, FileAttributes.Normal);
            var folder = Publish(stage, desktop, $"Passload - {FileName(name)} - {date}", true);
            return new DeviceDelivery(name, text, [folder], local);
        }
        finally
        {
            // These are the individual paths created in this attempt, including an interrupted file.
            if (Directory.Exists(stage))
            {
                foreach (var path in staged) File.Delete(path);
                Directory.Delete(stage);
            }
        }
    }

    internal static string FileName(string? name)
    {
        var leaf = (name ?? "").Replace('\\', '/').Split('/')[^1];
        var clean = DeviceWire.Name(leaf, "Passload", 0x100);
        clean = string.Concat(clean.Select(c => "<>:\"/\\|?*".Contains(c) ? '_' : c)).Trim(' ', '.');
        if (clean.Length == 0) clean = "Passload";
        var first = clean.Split('.')[0].TrimEnd(' ');
        if (first.ToUpperInvariant() is "CON" or "PRN" or "AUX" or "NUL" or "CONIN$" or "CONOUT$" ||
            first.Length == 4 && (first.StartsWith("LPT", StringComparison.OrdinalIgnoreCase) || first.StartsWith("COM", StringComparison.OrdinalIgnoreCase)) &&
            "123456789¹²³".Contains(first[3])) clean = "_" + clean;

        var extension = Path.GetExtension(clean);
        if (Encoding.UTF8.GetByteCount(extension) > 24) extension = "";
        var stem = extension.Length == 0 ? clean : clean[..^extension.Length];
        stem = string.Concat(stem.EnumerateRunes().Take(40).Select(r => r.ToString()));
        if (ShortcutExtensions.Contains(extension)) extension += ".download";
        return stem.TrimEnd(' ', '.') + extension;
    }

    private static string WithSuffix(string name, string suffix, bool directory = false)
    {
        var extension = directory ? "" : Path.GetExtension(name);
        return name[..(name.Length - extension.Length)] + suffix + extension;
    }

    private static string Publish(string source, string destination, string name, bool directory)
    {
        for (var index = 1; index <= 1000; index++)
        {
            var candidate = Path.Combine(destination, index == 1 ? name : WithSuffix(name, $" ({index})", directory));
            try
            {
                if (directory) Directory.Move(source, candidate);
                else File.Move(source, candidate, overwrite: false);
                return candidate;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException && (File.Exists(candidate) || Directory.Exists(candidate))) { }
        }
        throw new IOException("No available filename on desktop");
    }

    private static void MarkDownloaded(string path)
    {
        if (!OperatingSystem.IsWindows()) return;
        // Explorer keeps the Internet zone after a move on NTFS. Some Desktop drives do not support ADS.
        try { File.WriteAllText(path + ":Zone.Identifier", "[ZoneTransfer]\r\nZoneId=3\r\n"); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or NotSupportedException) { }
    }
}
