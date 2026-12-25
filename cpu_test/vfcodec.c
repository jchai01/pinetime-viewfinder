/* Small grey video codec with a decoder sized for a Cortex-M4 with little RAM.
 * 8x8 blocks, DC/V/H/TM intra prediction, optional half-pel motion compensation,
 * integer DCT, adaptive binary range coder. Contexts reset on key frames.
 * Build with -DENCODER for the host library (encoder + decoder), without for the watch. */
#include <stdint.h>
typedef uint8_t u8; typedef uint16_t u16; typedef uint32_t u32; typedef int16_t i16;
#define R 16                       /* motion range, whole pixels */
#ifndef MAXW
#define MAXW 136
#define MAXH 240
#define INTER 1
#endif
/* Inter: one ring of H+R+9 lines holds both old and new frame, not two full frames.
 * Intra only: a 16-line ring is enough. */
#define RINGMAX (INTER ? MAXH + R + 9 : 16)
#define NCTX 96
enum { C_SKIP=0, C_INTER=3, C_MODE=4, C_CBF=8, C_SIG=12, C_LAST=36, C_GT=44, C_MV=60 };

typedef struct {
  int w, h, inter, ring, base, oldbase, key, q;
  u32 range, code; const u8 *in, *end;
  u16 ctx[NCTX];
  u8 acbf[MAXW/8+1], lcbf;
  int pmx, pmy;
  u8 buf[MAXW * RINGMAX];
} S;

static const u8 zz[64]={0,1,8,16,9,2,3,10,17,24,32,25,18,11,4,5,12,19,26,33,40,48,41,34,27,20,13,6,7,14,21,28,
 35,42,49,56,57,50,43,36,29,22,15,23,30,37,44,51,58,59,52,45,38,31,39,46,53,60,61,54,47,55,62,63};
static const u8 bucket[64]={0,1,1,2,2,2,3,3,3,3,4,4,4,4,4,5,5,5,5,5,5,6,6,6,6,6,6,6,6,6,6,6,6,6,6,6,
 7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7,7};
static inline int clip8(int v){ return (unsigned)v>255 ? (v<0?0:255) : v; }
static inline int clampi(int v,int a,int b){ return v<a?a:v>b?b:v; }
static inline u8 *line(S*s,int base,int y){ int l=base+y; if(l>=s->ring) l-=s->ring; return s->buf+l*s->w; }
static inline u8 *cur(S*s,int y){ return s->inter ? line(s,s->base,y) : s->buf+(y&15)*s->w; }

/* ctx = 12-bit probability of 0 <<4 | count; adapts fast at first, then slowly */
static inline void adapt(u16*c,int bit){
  int n=*c&15, p=*c>>4, r=n<4?n+1:5;
  if(bit) p-=p>>r; else p+=(4096-p)>>r;
  p=clampi(p,32,4064); if(n<4)n++;
  *c=p<<4|n;
}
static inline int dbit(S*s,int ci){
  u16*c=&s->ctx[ci]; u32 b=(s->range>>12)*(*c>>4); int bit;
  if(s->code<b){ s->range=b; bit=0; } else { s->code-=b; s->range-=b; bit=1; }
  adapt(c,bit);
  while(s->range<(1u<<24)){ s->range<<=8; s->code=s->code<<8|(s->in<s->end?*s->in++:0); }
  return bit;
}
static inline int dbyp(S*s){
  s->range>>=1; int b=s->code>=s->range; if(b) s->code-=s->range;
  while(s->range<(1u<<24)){ s->range<<=8; s->code=s->code<<8|(s->in<s->end?*s->in++:0); }
  return b;
}
static int dmag(S*s,int ci,int nctx){          /* unary with contexts, then exp-golomb */
  int v=0; while(v<14 && dbit(s,ci+(v<nctx?v:nctx-1))) v++;
  if(v==14){ int k=0; while(k<12&&dbyp(s))k++; int x=0; for(int i=0;i<k;i++)x=x<<1|dbyp(s); v+=(1<<k)-1+x; }
  return v;
}
static int dmv(S*s,int ci){ int m=dmag(s,ci,8); return m&&dbyp(s)?-m:m; }

/* ---- shared reconstruction ---- */
static void idct1(int*o,int s0,int s1,int s2,int s3,int s4,int s5,int s6,int s7,int rnd,int sh,int st){
  int e0=64*(s0+s4), e1=64*(s0-s4), e2=83*s2+36*s6, e3=36*s2-83*s6;
  int a=e0+e2,b=e1+e3,c=e1-e3,d=e0-e2;
  int o0=89*s1+75*s3+50*s5+18*s7, o1=75*s1-18*s3-89*s5-50*s7;
  int o2=50*s1-89*s3+18*s5+75*s7, o3=18*s1-50*s3+75*s5-89*s7;
  a+=rnd;b+=rnd;c+=rnd;d+=rnd;
  o[0]=(a+o0)>>sh;o[7*st]=(a-o0)>>sh;o[st]=(b+o1)>>sh;o[6*st]=(b-o1)>>sh;
  o[2*st]=(c+o2)>>sh;o[5*st]=(c-o2)>>sh;o[3*st]=(d+o3)>>sh;o[4*st]=(d-o3)>>sh;
}
/* k = dequantised coefficients, orthonormal scale x4 */
static void add_residual(S*s,int x,int y,const i16*k,int last){
  int t[64],r[8];
  if(last==0){ int d=(k[0]+16)>>5; if(!d)return;
    for(int j=0;j<8;j++){u8*p=cur(s,y+j)+x; for(int i=0;i<8;i++)p[i]=clip8(p[i]+d);} return; }
  for(int c=0;c<8;c++){ const i16*q=k+c;
    if(!(q[8]|q[16]|q[24]|q[32]|q[40]|q[48]|q[56])){ int v=(64*q[0]+64)>>7; for(int j=0;j<8;j++)t[j*8+c]=v; }
    else idct1(t+c,q[0],q[8],q[16],q[24],q[32],q[40],q[48],q[56],64,7,8); }
  for(int j=0;j<8;j++){ int*q=t+j*8; u8*p=cur(s,y+j)+x;
    idct1(r,q[0],q[1],q[2],q[3],q[4],q[5],q[6],q[7],512,10,1);
    for(int i=0;i<8;i++)p[i]=clip8(p[i]+r[i]); }
}
static void pred_intra(S*s,int x,int y,int m){
  u8 L[8]; u8 *up = y? cur(s,y-1)+x : 0; int tl;
  for(int j=0;j<8;j++) L[j]= x? cur(s,y+j)[x-1] : 128;
  if(!up && m!=2) m= m==0?0:(x?2:0);
  tl = (up&&x)?up[-1]:128;
  if(m==0){ int a=0,n=0; if(up){for(int i=0;i<8;i++)a+=up[i];n+=8;} if(x){for(int i=0;i<8;i++)a+=L[i];n+=8;}
    a = n==16?(a+8)>>4 : n==8?(a+4)>>3 : 128;
    for(int j=0;j<8;j++){u8*p=cur(s,y+j)+x;for(int i=0;i<8;i++)p[i]=a;} }
  else for(int j=0;j<8;j++){ u8*p=cur(s,y+j)+x; int d=L[j]-tl;
    if(m==1) for(int i=0;i<8;i++)p[i]=up[i];
    else if(m==2) for(int i=0;i<8;i++)p[i]=L[j];
    else for(int i=0;i<8;i++)p[i]=clip8(up[i]+d); }
}
/* mx,my in half pixels */
static void fetch(S*s,int x,int y,int mx,int my,u8*o){
  int px=x+(mx>>1), py=y+(my>>1), fx=mx&1, fy=my&1; u8 e[2][9]; 
  int inside = px>=0 && px+9<=s->w;
  const u8 *a=0,*b;
  for(int j=0;j<8+fy;j++){
    const u8*l=line(s,s->oldbase,clampi(py+j,0,s->h-1));
    if(inside) b=l+px; else { u8*t=e[j&1]; for(int i=0;i<9;i++)t[i]=l[clampi(px+i,0,s->w-1)]; b=t; }
    if(!fy){ if(!fx) for(int i=0;i<8;i++)o[i]=b[i]; else for(int i=0;i<8;i++)o[i]=(b[i]+b[i+1]+1)>>1; o+=8; }
    else if(j){ if(!fx) for(int i=0;i<8;i++)o[i]=(a[i]+b[i]+1)>>1;
      else for(int i=0;i<8;i++)o[i]=(a[i]+a[i+1]+b[i]+b[i+1]+2)>>2; o+=8; }
    a=b;
  }
}
static void pred_inter(S*s,int x,int y,int mx,int my){
  u8 t[64]; fetch(s,x,y,mx,my,t);
  for(int j=0;j<8;j++){u8*p=cur(s,y+j)+x;for(int i=0;i<8;i++)p[i]=t[j*8+i];}
}
static void begin(S*s,int key,int q){
  s->key=key; s->q=q; s->lcbf=0;
  if(key) for(int i=0;i<NCTX;i++) s->ctx[i]=2048<<4;
  for(int i=0;i<=MAXW/8;i++) s->acbf[i]=0;
  s->oldbase=s->base;
  if(s->inter){ s->base-=R+9; if(s->base<0) s->base+=s->ring; }
}
void vf_init(S*s,int w,int h,int inter){
  s->w=w;s->h=h;s->inter=inter;s->ring=inter?h+R+9:16;s->base=0;
}

/* ---- decoder: calls row() after every 8 finished lines ---- */
typedef void (*rowfn)(S*,int y);
int vf_decode(S*s,const u8*in,int n,rowfn row){
  begin(s,in[0]>>7,(in[0]&127)*2);
  s->in=in+1; s->end=in+n; s->range=0xffffffff; s->code=0;
  for(int i=0;i<4;i++) s->code=s->code<<8|(s->in<s->end?*s->in++:0);
  for(int y=0;y<s->h;y+=8){ s->pmx=s->pmy=0; s->lcbf=0;
    for(int x=0;x<s->w;x+=8){ int cbf=0,b=x>>3;
      int isP=!s->key&&s->inter, nb=s->lcbf+s->acbf[b];
      if(isP && dbit(s,C_SKIP+nb)) pred_inter(s,x,y,s->pmx,s->pmy);
      else {
        if(isP && dbit(s,C_INTER)){ s->pmx+=dmv(s,C_MV); s->pmy+=dmv(s,C_MV+8); pred_inter(s,x,y,s->pmx,s->pmy); }
        else { int m=dbit(s,C_MODE); m=m<<1|dbit(s,C_MODE+1+m); pred_intra(s,x,y,m); }
        cbf=dbit(s,C_CBF+nb);
      }
      if(cbf){ i16 k[64]; for(int i=0;i<32;i++)((u32*)(void*)__builtin_assume_aligned(k,2))[i]=0;
        int i=0,p1=0,p2=0,last=0,g=0;
        for(;i<64;i++){
          int sig = dbit(s,C_SIG+bucket[i]*3+p1+p2); p2=p1;p1=sig;
          if(sig){ int v=1+dmag(s,C_GT+g*8,8); if(v>1)g=1; last=i;
            k[zz[i]]=clampi((dbyp(s)?-v:v)*s->q,-32768,32767);
            if(i<63 && dbit(s,C_LAST+bucket[i])) break; }
        }
        add_residual(s,x,y,k,last);
      }
      s->lcbf=s->acbf[b]=cbf;
    }
    if(row) row(s,y);
  }
  return s->in-in;
}

#ifdef ENCODER
#include <stdlib.h>
#include <string.h>
#include <math.h>
typedef struct { S s; uint64_t low; u32 range; u8 cache; int64_t csz; u8*o; int n; double lam; } E;
static float L2[4097];
static void shiftlow(E*e){ if((u32)e->low<0xff000000u||(e->low>>32)){ u8 c=e->cache; do{ if(e->n>=0)e->o[e->n]=c+(u8)(e->low>>32); e->n++; c=0xff;}while(--e->csz); e->cache=(u8)(e->low>>24);} e->csz++; e->low=(u32)e->low<<8; }
static void ebit(E*e,int ci,int bit){ u16*c=&e->s.ctx[ci]; u32 b=(e->range>>12)*(*c>>4);
  if(!bit)e->range=b; else{e->low+=b;e->range-=b;} adapt(c,bit); while(e->range<(1u<<24)){e->range<<=8;shiftlow(e);} }
static void ebyp(E*e,int b){ e->range>>=1; if(b)e->low+=e->range; while(e->range<(1u<<24)){e->range<<=8;shiftlow(e);} }
static void emag(E*e,int ci,int nc,int v){ int i=0; for(;i<14;i++){int b=v>i; ebit(e,ci+(i<nc?i:nc-1),b); if(!b)return;}
  v-=14; int k=0; while(v>=(1<<(k+1))-1)k++; for(i=0;i<k;i++)ebyp(e,1); if(k<12)ebyp(e,0); v-=(1<<k)-1; for(i=k-1;i>=0;i--)ebyp(e,v>>i&1); }
static void emv(E*e,int ci,int v){ emag(e,ci,8,abs(v)); if(v)ebyp(e,v<0); }
static float cb(E*e,int ci,int b){ int p=e->s.ctx[ci]>>4; return b?L2[4096-p]:L2[p]; }
static float cmag(E*e,int ci,int nc,int v){ float r=0; for(int i=0;i<14;i++){int b=v>i; r+=cb(e,ci+(i<nc?i:nc-1),b); if(!b)return r;} return r+2*log2f(v-12)+1; }
static float cmv(E*e,int ci,int v){ return cmag(e,ci,8,abs(v))+(v!=0); }
static const int T[8][8]={{64,64,64,64,64,64,64,64},{89,75,50,18,-18,-50,-75,-89},{83,36,-36,-83,-83,-36,36,83},{75,-18,-89,-50,50,89,18,-75},{64,-64,-64,64,64,-64,-64,64},{50,-89,18,75,-75,-18,89,-50},{36,-83,83,-36,-36,83,-83,36},{18,-50,75,-89,89,-75,50,-18}};
/* quantise residual src - current prediction; returns last scan index or -1 */
static int quant(E*e,const u8*src,int x,int y,i16*lv,float*bits){
  S*s=&e->s; float d[8][8],t[8][8]; int last=-1;
  for(int j=0;j<8;j++){u8*p=cur(s,y+j)+x; for(int i=0;i<8;i++)d[j][i]=src[(y+j)*s->w+x+i]-p[i];}
  for(int j=0;j<8;j++)for(int u=0;u<8;u++){float a=0;for(int i=0;i<8;i++)a+=T[u][i]*d[j][i];t[j][u]=a;}
  for(int v=0;v<8;v++)for(int u=0;u<8;u++){float a=0;for(int j=0;j<8;j++)a+=T[v][j]*t[j][u];
    a=a/32768*4/s->q; int l=(int)(fabsf(a)+0.36f); lv[v*8+u]=a<0?-l:l; }
  for(int i=0;i<64;i++)if(lv[zz[i]])last=i;
  float r=0;int p1=0,p2=0,g=0; for(int i=0;i<=last;i++){int v=abs(lv[zz[i]]),sg=v>0; r+=cb(e,C_SIG+bucket[i]*3+p1+p2,sg);p2=p1;p1=sg;
    if(sg){r+=1+cmag(e,C_GT+g*8,8,v-1);if(v>1)g=1;if(i<63)r+=cb(e,C_LAST+bucket[i],i==last);}}
  *bits=r; return last;
}
static void recon(S*s,int x,int y,const i16*lv,int last){ i16 k[64]; for(int i=0;i<64;i++)k[i]=clampi(lv[i]*s->q,-32768,32767); add_residual(s,x,y,k,last); }
static float ssd(E*e,const u8*src,int x,int y){ float a=0; for(int j=0;j<8;j++){u8*p=cur(&e->s,y+j)+x;for(int i=0;i<8;i++){int d=src[(y+j)*e->s.w+x+i]-p[i];a+=d*d;}} return a; }
E*enc_new(int w,int h,int inter){ E*e=calloc(1,sizeof*e); vf_init(&e->s,w,h,inter); for(int i=1;i<=4096;i++)L2[i]=-log2f(i/4096.f); L2[0]=12; return e; }
S*dec_new(int w,int h,int inter){ S*s=calloc(1,sizeof*s); vf_init(s,w,h,inter); return s; }
static u8*g_out; static void cprow(S*s,int y){ for(int j=0;j<8;j++)memcpy(g_out+(y+j)*s->w,cur(s,y+j),s->w); }
int dec_frame(S*s,const u8*in,int n,u8*out){ g_out=out; return vf_decode(s,in,n,cprow); }
static int sad(const u8*src,int w,const u8*t){int a=0;for(int j=0;j<8;j++)for(int i=0;i<8;i++)a+=abs(src[j*w+i]-t[j*8+i]);return a;}
const u8*dec_buf(S*s){return s->buf;}
void enc_copy(E*e,u8*o){ S*s=&e->s; int y=s->inter?0:s->h-16; for(;y<s->h;y++)memcpy(o+y*s->w,cur(s,y),s->w); }
int enc_frame(E*e,const u8*src,int key,int q2,u8*out){
  S*s=&e->s; begin(s,key,q2*2); out[0]=key<<7|q2; e->o=out+1; e->n=-1; e->low=0;e->range=0xffffffff;e->cache=0;e->csz=1;
  float qs=s->q/4.f, lam=0.14f*qs*qs, lsad=0.35f*qs;
  for(int y=0;y<s->h;y+=8){ s->pmx=s->pmy=0; s->lcbf=0;
    for(int x=0;x<s->w;x+=8){ int b=x>>3,isP=!key&&s->inter,nb=s->lcbf+s->acbf[b];
      float best=1e30; int bm=0,bl=-1,bx=0,by=0; i16 bk[64],lv[64]; float bits;
      const u8*sp=src+y*s->w+x;
      #define TRY(M,HB) { int l=quant(e,src,x,y,lv,&bits); float hb=(HB); u8 sv[64]; \
        for(int j=0;j<8;j++)memcpy(sv+j*8,cur(s,y+j)+x,8); \
        float j0=ssd(e,src,x,y)+lam*(hb+cb(e,C_CBF+nb,0)); if(j0<best){best=j0;bm=M;bl=-1;bx=mx;by=my;} \
        if(l>=0){ recon(s,x,y,lv,l); float j1=ssd(e,src,x,y)+lam*(hb+cb(e,C_CBF+nb,1)+bits); \
          if(j1<best){best=j1;bm=M;bl=l;bx=mx;by=my;memcpy(bk,lv,sizeof bk);} \
          for(int j=0;j<8;j++)memcpy(cur(s,y+j)+x,sv+j*8,8);} }
      int mx=s->pmx,my=s->pmy;
      if(isP){
        pred_inter(s,x,y,mx,my); float j=ssd(e,src,x,y)+lam*cb(e,C_SKIP+nb,1); best=j;bm=5;
        float hb0=cb(e,C_SKIP+nb,0)+cb(e,C_INTER,1);
        TRY(4,hb0+cmv(e,C_MV,0)+cmv(e,C_MV+8,0));
        u8 t[64]; float bc=1e30; int cx=0,cy=0;
        for(int v=-R+1;v<R;v++)for(int u=-R+1;u<R;u++){ fetch(s,x,y,u*2,v*2,t); float c=sad(sp,s->w,t)+lsad*(cmv(e,C_MV,u*2-s->pmx)+cmv(e,C_MV+8,v*2-s->pmy)); if(c<bc){bc=c;cx=u*2;cy=v*2;} }
        int ox=cx,oy=cy; for(int v=-1;v<2;v++)for(int u=-1;u<2;u++){ fetch(s,x,y,ox+u,oy+v,t); float c=sad(sp,s->w,t)+lsad*(cmv(e,C_MV,ox+u-s->pmx)+cmv(e,C_MV+8,oy+v-s->pmy)); if(c<bc){bc=c;cx=ox+u;cy=oy+v;} }
        mx=cx;my=cy; pred_inter(s,x,y,mx,my); TRY(4,hb0+cmv(e,C_MV,mx-s->pmx)+cmv(e,C_MV+8,my-s->pmy));
      }
      for(int m=0;m<4;m++){ pred_intra(s,x,y,m); TRY(m,(isP?cb(e,C_SKIP+nb,0)+cb(e,C_INTER,0):0)+cb(e,C_MODE,m>>1)+cb(e,C_MODE+1+(m>>1),m&1)); }
      if(isP) ebit(e,C_SKIP+nb,bm==5);
      if(bm==5) pred_inter(s,x,y,s->pmx,s->pmy);
      else { if(isP) ebit(e,C_INTER,bm==4);
        if(bm==4){ emv(e,C_MV,bx-s->pmx); emv(e,C_MV+8,by-s->pmy); s->pmx=bx;s->pmy=by; pred_inter(s,x,y,bx,by); }
        else { ebit(e,C_MODE,bm>>1); ebit(e,C_MODE+1+(bm>>1),bm&1); pred_intra(s,x,y,bm); }
        ebit(e,C_CBF+nb,bl>=0);
        if(bl>=0){ int p1=0,p2=0,g=0; for(int i=0;i<=bl;i++){int l=bk[zz[i]],v=abs(l),sg=v>0; ebit(e,C_SIG+bucket[i]*3+p1+p2,sg);p2=p1;p1=sg;
          if(sg){emag(e,C_GT+g*8,8,v-1);if(v>1)g=1;ebyp(e,l<0);if(i<63)ebit(e,C_LAST+bucket[i],i==bl);}} recon(s,x,y,bk,bl); }
      }
      s->lcbf=s->acbf[b]=bl>=0;
    } }
  for(int i=0;i<5;i++)shiftlow(e);
  int n=e->n+1; while(n>1&&out[n-1]==0)n--; return n;   /* decoder reads zeros past the end */
}
#else
/* ---- watch build: decode + convert to RGB565 lines, SPI replaced by a sink buffer ---- */
void *memset(void*d,int c,unsigned n){u8*p=d;while(n--)*p++=c;return d;}
void *memcpy(void*d,const void*s,unsigned n){u8*p=d;const u8*q=s;while(n--)*p++=*q++;return d;}
void __aeabi_memclr4(void*d,unsigned n){u32*p=d;for(;n>=4;n-=4)*p++=0;}
void __aeabi_memclr8(void*d,unsigned n){__aeabi_memclr4(d,n);}
void __aeabi_memclr(void*d,unsigned n){memset(d,0,n);}
void __aeabi_memcpy(void*d,const void*s,unsigned n){memcpy(d,s,n);}
S st; u16 lut[256]; u16 outline[240];
static void row(S*s,int y){
  for(int j=0;j<8;j++){ const u8*p=cur(s,y+j); u16*o=outline; int w=s->w;
#if SCALE2==4                               /* x2: line is sent to the screen twice */
    u32*o2=(u32*)o; for(int i=0;i<w;i++){u32 v=lut[p[i]];o2[i]=v|v<<16;}
#elif SCALE2==3                             /* x1.5 */
    for(int i=0;i<w;i+=2){u16 a=lut[p[i]];o[0]=a;o[1]=a;o[2]=lut[p[i+1]];o+=3;}
#else
    for(int i=0;i<w;i++)o[i]=lut[p[i]];
#endif
    __asm volatile("":::"memory"); }
}
const u8*w_buf(void){return st.buf;}
void w_init(void){ for(int i=0;i<256;i++){u16 v=(i>>3)<<11|(i>>2)<<5|i>>3; lut[i]=v>>8|v<<8;} vf_init(&st,MAXW,MAXH,INTER); }
void w_frame(const u8*in,int n){ vf_decode(&st,in,n,row); }
#endif
