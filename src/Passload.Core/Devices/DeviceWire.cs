using System.Buffers.Binary;
using System.Net;
using System.Net.Http.Headers;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Passload.Core;

internal static class DeviceWire
{
    public const int Port = 47832;
    public const int FrameSize = 256 * 1024;
    public const int ControlSize = 4096;
    public const int MaxFiles = 64;
    public const int MaxTextLength = 32_000;
    private const int Overhead = 28;
    private const string Alphabet = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
    private static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web) { MaxDepth = 8 };

    public static string GenerateCode() => string.Create(16, RandomNumberGenerator.GetBytes(16),
        (characters, bytes) => { for (var i = 0; i < bytes.Length; i++) characters[i] = Alphabet[bytes[i] & 31]; });

    public static byte[] Key(byte[] root, string purpose) => HMACSHA256.HashData(root,
        Encoding.UTF8.GetBytes("passload/device/v1/" + purpose));

    public static string Hex(ReadOnlySpan<byte> bytes) => Convert.ToHexStringLower(bytes);
    public static string Id() => Hex(RandomNumberGenerator.GetBytes(16));
    public static bool IsId(string? value) => value is { Length: 32 } && value.All(c => c is >= '0' and <= '9' or >= 'a' and <= 'f');

    public static byte[] JsonBytes<T>(T value) => JsonSerializer.SerializeToUtf8Bytes(value, Json);
    public static T FromJson<T>(byte[] value) => JsonSerializer.Deserialize<T>(value, Json) ?? throw new InvalidDataException();

    public static string Name(string? value, string fallback, int maximum = 80)
    {
        var clean = string.Concat((value ?? "").EnumerateRunes()
            .Where(r => Rune.GetUnicodeCategory(r) is not (System.Globalization.UnicodeCategory.Control or System.Globalization.UnicodeCategory.Format))
            .Take(maximum).Select(r => r.ToString())).Trim();
        return clean.Length == 0 ? fallback : clean;
    }

    public static async Task<byte[]> ReadAsync(Stream source, byte[] key, int index, int maximum, CancellationToken token)
    {
        var header = new byte[4];
        using var idle = CancellationTokenSource.CreateLinkedTokenSource(token);
        idle.CancelAfter(TimeSpan.FromSeconds(45));
        await source.ReadExactlyAsync(header, idle.Token);
        var size = BinaryPrimitives.ReadInt32BigEndian(header);
        if (size < Overhead || size > maximum + Overhead) throw new InvalidDataException();
        var packet = new byte[size];
        await source.ReadExactlyAsync(packet, idle.Token);
        BinaryPrimitives.WriteInt32BigEndian(header, index);
        var data = new byte[size - Overhead];
        using var cipher = new AesGcm(key, 16);
        cipher.Decrypt(packet.AsSpan(0, 12), packet.AsSpan(12, data.Length), packet.AsSpan(size - 16), data, header);
        return data;
    }

    public static async Task WriteAsync(Stream destination, byte[] key, int index, byte[] data, CancellationToken token)
    {
        var packet = new byte[4 + Overhead + data.Length];
        BinaryPrimitives.WriteInt32BigEndian(packet, packet.Length - 4);
        RandomNumberGenerator.Fill(packet.AsSpan(4, 12));
        var aad = new byte[4];
        BinaryPrimitives.WriteInt32BigEndian(aad, index);
        using var cipher = new AesGcm(key, 16);
        cipher.Encrypt(packet.AsSpan(4, 12), data, packet.AsSpan(16, data.Length), packet.AsSpan(packet.Length - 16), aad);
        await destination.WriteAsync(packet, token);
        await destination.FlushAsync(token);
    }
}

internal sealed class DeviceRelay : IDisposable
{
    internal static readonly Uri Public = new("https://ppng.io/passload-devices-v1/");
    private readonly HttpClient _client = new(new SocketsHttpHandler
    {
        AllowAutoRedirect = false,
        UseCookies = false,
        PooledConnectionIdleTimeout = TimeSpan.FromMinutes(2),
        ConnectTimeout = TimeSpan.FromSeconds(8)
    }) { Timeout = Timeout.InfiniteTimeSpan };
    private readonly Uri _origin;

    public DeviceRelay(Uri origin) => _origin = origin;

    public async Task<T> ReadAsync<T>(byte[] root, string route, TimeSpan wait,
        Func<Stream, CancellationToken, Task<T>> read, CancellationToken token)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(wait);
        using var response = await _client.GetAsync(Address(root, route), HttpCompletionOption.ResponseHeadersRead, deadline.Token);
        response.EnsureSuccessStatusCode();
        await using var stream = await response.Content.ReadAsStreamAsync(deadline.Token);
        var result = await read(stream, deadline.Token);
        if (await stream.ReadAsync(new byte[1], deadline.Token) != 0) throw new InvalidDataException();
        return result;
    }

    public async Task PostAsync(byte[] root, string route, byte[] key, byte[] data, CancellationToken token)
    {
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(TimeSpan.FromSeconds(22));
        using var sealedData = new MemoryStream();
        await DeviceWire.WriteAsync(sealedData, key, 0, data, deadline.Token);
        using var content = new ByteArrayContent(sealedData.ToArray());
        content.Headers.ContentType = new MediaTypeHeaderValue("application/octet-stream");
        using var request = new HttpRequestMessage(HttpMethod.Post, Address(root, route)) { Content = content };
        using var response = await _client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, deadline.Token);
        response.EnsureSuccessStatusCode();
        // Piping responses are small status logs. Drain them so the connection can be reused.
        await using var reply = await response.Content.ReadAsStreamAsync(deadline.Token);
        var log = new byte[4096];
        var read = await reply.ReadAtLeastAsync(log, log.Length, false, deadline.Token);
        if (read == log.Length || Encoding.UTF8.GetString(log, 0, read).Contains("[ERROR]", StringComparison.Ordinal))
            throw new IOException("Relay disconnected");
    }

    private Uri Address(byte[] root, string route) => new(_origin, DeviceWire.Hex(DeviceWire.Key(root, "relay/" + route)));
    public void Dispose() => _client.Dispose();
}
