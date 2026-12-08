using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;

namespace PocketDesk;

/// <summary>Grabs one monitor with GDI, detects whether anything changed, and encodes JPEG frames.</summary>
sealed class Capturer : IDisposable
{
    Bitmap? full, scaled;
    byte[] prev = Array.Empty<byte>(), cur = Array.Empty<byte>();
    static readonly ImageCodecInfo Jpeg = ImageCodecInfo.GetImageEncoders().First(e => e.FormatID == ImageFormat.Jpeg.Guid);

    public int Width => full?.Width ?? 0;
    public int Height => full?.Height ?? 0;

    /// <summary>Captures the screen area. Returns true if the picture differs from the previous capture.</summary>
    public bool Grab(Rectangle b)
    {
        if (full == null || full.Width != b.Width || full.Height != b.Height)
        {
            full?.Dispose();
            full = new Bitmap(b.Width, b.Height, PixelFormat.Format32bppRgb);
            prev = Array.Empty<byte>();
        }
        using (var g = Graphics.FromImage(full))
            g.CopyFromScreen(b.X, b.Y, 0, 0, b.Size, CopyPixelOperation.SourceCopy);

        var data = full.LockBits(new Rectangle(0, 0, full.Width, full.Height), ImageLockMode.ReadOnly, PixelFormat.Format32bppRgb);
        try
        {
            int n = Math.Abs(data.Stride) * full.Height;
            if (cur.Length != n) cur = new byte[n];
            Marshal.Copy(data.Scan0, cur, 0, n);
        }
        finally { full.UnlockBits(data); }

        bool changed = !cur.AsSpan().SequenceEqual(prev);
        (prev, cur) = (cur, prev);
        return changed;
    }

    public byte[] Encode(int maxWidth, int quality)
    {
        if (full == null) return Array.Empty<byte>();
        Bitmap src = full;
        int w = full.Width, h = full.Height;
        if (w > maxWidth)
        {
            h = Math.Max(1, (int)Math.Round(h * (double)maxWidth / w));
            w = maxWidth;
            if (scaled == null || scaled.Width != w || scaled.Height != h)
            {
                scaled?.Dispose();
                scaled = new Bitmap(w, h, PixelFormat.Format24bppRgb);
            }
            using var g = Graphics.FromImage(scaled);
            g.CompositingMode = CompositingMode.SourceCopy;
            g.PixelOffsetMode = PixelOffsetMode.Half;
            g.InterpolationMode = full.Width > w * 1.6 ? InterpolationMode.HighQualityBilinear : InterpolationMode.Bilinear;
            g.DrawImage(full, new Rectangle(0, 0, w, h));
            src = scaled;
        }
        using var ms = new MemoryStream(128 * 1024);
        using var ep = new EncoderParameters(1);
        ep.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, (long)Math.Clamp(quality, 20, 95));
        src.Save(ms, Jpeg, ep);
        return ms.ToArray();
    }

    public void Dispose()
    {
        full?.Dispose(); scaled?.Dispose();
        full = scaled = null;
    }
}
