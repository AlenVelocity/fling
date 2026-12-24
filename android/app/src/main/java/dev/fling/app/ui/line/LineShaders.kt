package dev.fling.app.ui.line

/**
 * What the pocket is drawn with, in OpenGL ES 3.0. All of it gives colours
 * that are already multiplied with their alpha.
 */
internal object LineShaders {
    // Where the light comes from, and how far height moves a shadow.
    private const val LIGHT = """
const vec3 LD=vec3(-.40430,-.59682,.69307);
const vec2 SL=vec2(.58333,.86111);
"""

    private const val HEAD = """#version 300 es
precision highp float; precision highp int; precision highp sampler2D;
uniform vec2 uRes;
vec3 toLin(vec3 c){ return c*c; }
vec3 toSrgb(vec3 c){ return sqrt(max(c,0.)); }
"""

    // The paper between its points is a smooth surface through them, a cubic
    // B-spline over the texture that holds them.
    private const val SURFACE = """
uniform highp sampler2D uP; uniform vec2 uN; in vec2 a;
void bs(float t, out vec4 w, out vec4 d, out vec4 q){
  float s=1.-t;
  w=vec4(s*s*s,3.*t*t*t-6.*t*t+4.,-3.*t*t*t+3.*t*t+3.*t+1.,t*t*t)/6.;
  d=vec4(-s*s,3.*t*t-4.*t,-3.*t*t+2.*t+1.,t*t)*.5;
  q=vec4(s,3.*t-2.,1.-3.*t,t);
}
void surf(vec2 g, out vec4 p, out vec4 pu, out vec4 pv, out vec3 lap){
  g=clamp(g,vec2(0),uN); vec2 i=min(floor(g),uN-1.),f=g-i;
  vec4 wx,dx,qx,wy,dy,qy; bs(f.x,wx,dx,qx); bs(f.y,wy,dy,qy);
  p=pu=pv=vec4(0); lap=vec3(0); ivec2 o=ivec2(i);
  for(int y=0;y<4;y++) for(int x=0;x<4;x++){
    vec4 c=texelFetch(uP,o+ivec2(x,y),0);
    p+=c*wx[x]*wy[y]; pu+=c*dx[x]*wy[y]; pv+=c*wx[x]*dy[y]; lap+=c.xyz*(qx[x]*wy[y]+wx[x]*qy[y]);
  }
}
"""

    /** Fills a target whose first row is the top. */
    private const val FILL = """
out vec2 vUv;
void main(){ vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2); vUv=p; gl_Position=vec4(p*2.-1.,0,1); }
"""

    /** Fills the screen, with vUv from its top left. */
    private const val FILL_SCREEN = """
out vec2 vUv;
void main(){ vec2 p=vec2((gl_VertexID<<1)&2,gl_VertexID&2); vUv=vec2(p.x,1.-p.y); gl_Position=vec4(p*2.-1.,0,1); }
"""

    /** The shadow a sheet casts on what is behind it: near ones in red, far ones in green. */
    const val CAST_V = HEAD + SURFACE + LIGHT + """
uniform float uFloor; out float vH; out vec2 vUv;
void main(){
  vec4 p,pu,pv; vec3 l; surf(a,p,pu,pv,l); vH=p.z; vUv=a/uN;
  vec2 q=(p.xy+SL*(p.z-uFloor)+vec2(3.,7.))/uRes; gl_Position=vec4(q*2.-1.,0,1);
}
"""
    const val CAST_F = HEAD + """
in float vH; in vec2 vUv; out vec4 o; uniform float uA; uniform vec4 uCrop;
void main(){
  vec2 q=(vUv-uCrop.xy)/uCrop.zw; if(q.x<0.||q.x>1.||q.y<0.||q.y>1.) discard;
  float h=smoothstep(28.,110.,vH); o=vec4(1.-h,h,0,1)*uA;
}
"""

    /** Near shadows are sharp and far ones soft. */
    const val BLUR_V = HEAD + FILL
    const val BLUR_F = HEAD + """
in vec2 vUv; out vec4 o; uniform sampler2D uT; uniform vec2 uDir,uSig;
void main(){
  // Between two taps lie this many pixels, and the smaller copy has them all in one.
  vec4 s=vec4(0); float t=0.; vec2 ld=max(log2(uSig*.5*length(uDir*vec2(textureSize(uT,0)))),0.);
  for(int i=-6;i<=6;i++){
    float x=float(i)*.5,w=exp(-.5*x*x); t+=w;
    s.r+=w*textureLod(uT,vUv+uDir*x*uSig.r,ld.r).r;
    s.g+=w*textureLod(uT,vUv+uDir*x*uSig.g,ld.g).g;
  }
  o=vec4((s/t).rg,0,1);
}
"""

    const val WALL_V = HEAD + FILL_SCREEN
    const val WALL_F = HEAD + """
in vec2 vUv; out vec4 o; uniform sampler2D uT; uniform vec3 uTint; uniform float uA;
void main(){ vec2 s=texture(uT,vUv).rg; float a=1.-(1.-uA*s.r)*(1.-uA*.62*s.g); o=vec4(uTint*a,a); }
"""

    /** A band along a seam. aR is x, y, how far below the seam, and how far along it from its middle. */
    const val BAND_V = HEAD + """
in vec4 aR; out vec2 vAt;
void main(){ vAt=aR.zw; vec2 q=aR.xy/uRes; gl_Position=vec4(q.x*2.-1.,1.-q.y*2.,0,1); }
"""

    /** The shadow of a seam on what is behind it. uCast is how far it falls, how soft it is and how dark. */
    const val SHADE_F = HEAD + """
in vec2 vAt; out vec4 o; uniform vec3 uTint,uCast;
void main(){
  float d=abs(vAt.x)-uCast.x; float a=uCast.z/(1.+exp(d*1.7/uCast.y));
  o=vec4(uTint*a,a);
}
"""

    /** The front of the pocket: cloth in uC, with an edge in uHem and stitches uSew.x below it, uSew.y thick. */
    const val FRONT_F = HEAD + """
in vec2 vAt; out vec4 o; uniform vec3 uC,uHem,uStitch; uniform vec2 uSew; uniform float uEdge,uA;
void main(){
  float px=max(fwidth(vAt.x),1e-4),in_=vAt.x*uA; float cover=smoothstep(-uEdge-px*.5,-uEdge+px*.5,in_);
  float hem=1.-smoothstep(uEdge-px*.5,uEdge+px*.5,in_);
  float ax=fwidth(vAt.y),dash=abs(fract(vAt.y/11.)-.5)*11.;
  float sew=(1.-smoothstep(3.-ax*.5,3.+ax*.5,dash))*(1.-smoothstep(uSew.y*.5-px*.5,uSew.y*.5+px*.5,abs(in_-uSew.x)));
  vec3 c=mix(uC,uHem,hem*step(1e-3,uEdge)); c=mix(c,uStitch,sew);
  o=vec4(c,1.)*cover;
}
"""

    const val SHEET_V = HEAD + SURFACE + """
uniform mat4 uProj; uniform vec2 uCell;
out vec3 vN; out vec2 vUv; out float vK;
void main(){
  vec4 p,pu,pv; vec3 l; surf(a,p,pu,pv,l);
  // Where it is folded right over there is no such direction, and half of one would be a black triangle.
  vec3 c=cross(pu.xyz/uCell.x,pv.xyz/uCell.y); vN=c/max(length(c),1e-4);
  vK=dot(l,vN)/(uCell.x*uCell.y); vUv=a/uN;
  gl_Position=uProj*vec4(p.xyz,1.);
}
"""
    const val SHEET_F = HEAD + LIGHT + """
in vec3 vN; in vec2 vUv; in float vK; out vec4 o;
uniform sampler2D uItem,uNum; uniform vec3 uPlain,uInk,uMark;
uniform vec2 uSize; uniform vec4 uCrop; uniform float uRound,uBadge,uMix,uHush;
void main(){
  // The part that is to be seen, with its round corners.
  float cover=1.;
  if(uRound>0.||uCrop.z<1.||uCrop.w<1.){
    vec2 half_=uCrop.zw*uSize*.5,q=abs((vUv-uCrop.xy)*uSize-half_)-half_+uRound;
    float d=length(max(q,0.))+min(max(q.x,q.y),0.)-uRound; float px=fwidth(d);
    cover=1.-smoothstep(-px*.5,px*.5,d); if(cover<=0.) discard;
  }
  vec3 plain=toLin(uPlain),al=mix(plain,toLin(texture(uItem,vUv,-.6).rgb),uMix*(1.-uHush));

  // The number of those that go together.
  if(uBadge>.001){
    vec2 q=(vUv*vec2(268.,303.)-vec2(230.,38.))/uBadge; float r=length(q),px=fwidth(r);
    float disc=1.-smoothstep(23.5-px*.5,23.5+px*.5,r);
    vec3 b=mix(toLin(uMark),toLin(uInk),smoothstep(20.5-px*.5,20.5+px*.5,r));
    vec2 n=q/44.+.5; float m=(n.x>0.&&n.x<1.&&n.y>0.&&n.y<1.)?texture(uNum,n).a:0.;
    al=mix(al,mix(b,toLin(uInk),m),disc);
  }

  // It stays as it was taken. Folds only make it a little darker, and nothing shines on it.
  vec3 n=normalize(length(vN)>1e-3?vN:vec3(0,0,1)); float side=n.z<0.?-1.:1.; n*=side;
  if(side<0.) al=mix(al,plain,.7);
  float lit=(max(dot(n,LD),0.)*.91+.30*(.55+.45*(.5-.5*n.y))*(.6+.4*n.z))/(LD.z*.91+.30*.775);
  float dark=(1.-min(lit,1.))*.62+(1.-clamp(1.-max(vK*side,0.)*11.,.5,1.))*.25;
  o=vec4(toSrgb(al*(1.-min(dark,.5))),1.)*cover;
}
"""
}
