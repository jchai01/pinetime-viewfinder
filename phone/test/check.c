/* check CLIP OUT Q: decodes EncoderTest's output with the reference decoder and compares; also sizes against the C encoder */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
enum { N = 176 * 240 };
void *enc_new(int, int, int), *dec_new(int, int, int); int enc_frame(void *, const uint8_t *, int, int, uint8_t *), dec_frame(void *, const uint8_t *, int, uint8_t *);
int main(int c, char **v) {
  FILE *clip = fopen(v[1], "rb"), *f = fopen(v[2], "rb"); int q = atoi(v[3]), k = 0, bad = 0; long cb = 0, jb = 0; double cs = 0, js = 0;
  static uint8_t src[N], rec[N], got[N], cgot[N], buf[60000], cbuf[60000], h[4]; void *d = dec_new(176, 240, 0), *e = enc_new(176, 240, 0), *d2 = dec_new(176, 240, 0);
  while (fread(h, 1, 4, f) == 4) { int n = h[0] << 24 | h[1] << 16 | h[2] << 8 | h[3]; if (fread(buf, 1, n, f) != n || fread(rec, 1, N, f) != N || fread(src, 1, N, clip) != N) return 2;
    dec_frame(d, buf, n, got); bad += !!memcmp(got, rec, N); int m = enc_frame(e, src, k % 8 == 0, q, cbuf); dec_frame(d2, cbuf, m, cgot);
    for (int i = 0; i < N; i++) { js += (got[i] - src[i]) * (got[i] - src[i]); cs += (cgot[i] - src[i]) * (cgot[i] - src[i]); } cb += m; jb += n; k++; }
  printf("q %d: %d pictures, %d decoded wrongly; java %ld bytes %.2f dB, C %ld bytes %.2f dB\n", q, k, bad, jb / k, 10 * log10(65025. * N * k / js), cb / k, 10 * log10(65025. * N * k / cs)); return bad || !k; }
