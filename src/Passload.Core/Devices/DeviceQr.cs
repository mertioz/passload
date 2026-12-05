using QRCoder;

namespace Passload.Core;

public static class DeviceQr
{
    public static byte[] Png(string code)
    {
        using var qr = Qr(code);
        using var image = new PngByteQRCode(qr);
        return image.GetGraphic(5);
    }

    public static string Terminal(string code)
    {
        using var qr = Qr(code);
        using var render = new AsciiQRCode(qr);
        return render.GetGraphic(1, "██", "  ", drawQuietZones: true);
    }

    private static QRCodeData Qr(string code) => QRCodeGenerator.GenerateQrCode("PASSLOAD-PAIR:" + code,
        QRCodeGenerator.ECCLevel.M);
}
