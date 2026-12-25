package local.viewfinder;
import java.io.*; import java.nio.file.*;
/** EncoderTest CLIP.gray OUT Q N: codes N pictures; OUT gets for each: u32 length, the bytes, the picture the encoder expects. */
class EncoderTest {
  public static void main(String[] a) throws Exception {
    byte[] clip = Files.readAllBytes(Paths.get(a[0])); int q = Integer.parseInt(a[2]), size = Encoder.W * Encoder.H, count = Math.min(Integer.parseInt(a[3]), clip.length / size);
    Encoder e = new Encoder(); byte[] in = new byte[size], out = new byte[60000], rec = new byte[size]; long bytes = 0, t = 0;
    try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(a[1])))) {
      for (int f = 0; f < count; f++) {
        System.arraycopy(clip, f * size, in, 0, size);
        long s = System.nanoTime(); int n = e.encode(in, f % 8 == 0, q, out); t += System.nanoTime() - s;
        for (int i = 0; i < size; i++) rec[i] = (byte) e.rec[i];
        o.writeInt(n); o.write(out, 0, n); o.write(rec); bytes += n; } }
    System.out.printf("java: %d pictures, %d bytes each, %.1f ms each%n", count, bytes / count, t / 1e6 / count);
  }
}
