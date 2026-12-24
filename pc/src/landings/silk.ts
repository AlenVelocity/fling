// Silk: everything lands as a sheet of heavy silk with the thing printed on it,
// and the gust it brings goes through the windows, which for that moment are
// cloth as well.
//
// The cloth is real (weave.ts). Without a still of the screen the sheet is all
// there is: it throws its shadow on the live desktop and the windows stay as
// they are.

import { PASS, QUAD, clamp, type Gl, type Mesh, type Program, type Target, type Texture, type Values } from "./gl";
import { APART, LIGHT_GLSL, Later, REST_GLSL, SLANT, type Landing, type Lying, type Picture, type Point, type Throw } from "./landing";
import { LAYER_GLSL, NOTHING, type Screen } from "./screen";
import { Room, type Pane, type Ring, type Wake, type Wall } from "./silk-room";
import { Sheet } from "./silk-sheet";
import type { Weave } from "./weave";

/** Things lying on the screen that the moving desktop goes around. */
const LIE = 8;
/** The map of what is above the screen reaches this far beyond its edges. */
const MARGIN = { left: 80, top: 80, right: 320, bottom: 420 };

// ----- shaders ----------------------------------------------------------------

/** A cloth is drawn as the smooth surface through its points (a cubic B-spline),
 *  so it needs few of them. `a` is a place on the grid, in cells. */
const SURFACE = `uniform highp sampler2D uP; uniform vec2 uN; in vec2 a;
  void weights(float t, out vec4 w, out vec4 d, out vec4 q){
    float s=1.-t; w=vec4(s*s*s,3.*t*t*t-6.*t*t+4.,-3.*t*t*t+3.*t*t+3.*t+1.,t*t*t)/6.;
    d=vec4(-s*s,3.*t*t-4.*t,-3.*t*t+2.*t+1.,t*t)*.5; q=vec4(s,3.*t-2.,1.-3.*t,t);
  }
  void surface(vec2 g, out vec4 p, out vec4 pu, out vec4 pv, out vec3 bent){
    g=clamp(g,vec2(0),uN); vec2 i=min(floor(g),uN-1.),f=g-i; vec4 wx,dx,qx,wy,dy,qy;
    weights(f.x,wx,dx,qx); weights(f.y,wy,dy,qy); p=pu=pv=vec4(0); bent=vec3(0); ivec2 o=ivec2(i);
    for(int y=0;y<4;y++) for(int x=0;x<4;x++){ vec4 c=texelFetch(uP,o+ivec2(x,y),0);
      p+=c*wx[x]*wy[y]; pu+=c*dx[x]*wy[y]; pv+=c*wx[x]*dy[y]; bent+=c.xyz*(qx[x]*wy[y]+wx[x]*qy[y]); }
  }`;

const LAYER = 90;

/** Shadows are kept in a map of the screen, in four layers: the higher what
 *  throws them, the softer. */
const SHADOWS = `uniform vec4 uMap; uniform sampler2D uSoft,uHigh;
  float shadeAt(vec2 q){ vec4 s=texture(uSoft,(q-uMap.xy)/uMap.zw); return 1.-(1.-.310*s.r)*(1.-.296*s.g)*(1.-.269*s.b)*(1.-.230*s.a); }`;

/** `uBehind` moves a sheet back in depth alone. Two that settle on each other
 *  come so close that the lower one would otherwise show through the upper. */
const SKIN = `${SURFACE} uniform mat4 uProj; uniform vec2 uCell; uniform float uCrease,uBehind; uniform vec2 uCorner,uSize;
  out vec3 vP,vN,vT; out vec2 vUv; out float vBent,vOff;
  void main(){
    vec4 p,pu,pv; vec3 l; surface(a,p,pu,pv,l); vP=p.xyz; vec3 tu=pu.xyz/uCell.x,tv=pv.xyz/uCell.y; vec3 n=normalize(cross(tu,tv));
    vBent=dot(l,n)/(uCell.x*uCell.y); n=normalize(n-uCrease*(tu*pu.w/uCell.x+tv*pv.w/uCell.y));
    vN=n; vT=tu; vUv=a/uN; vOff=length(p.xyz-vec3(uCorner+vUv*uSize,0)); gl_Position=uProj*vec4(p.xyz,1.);
    if(uBehind>0.){ vec4 q=uProj*vec4(p.xy,p.z-uBehind,1.); gl_Position.z=q.z/q.w*gl_Position.w; }
  }`;

/** A thread of silk scatters along itself, so the light runs down the folds and
 *  not in a dot (Ward). */
const SHEEN = `float ward(vec3 n, vec3 t, vec3 h, float nl, float nv, float ax, float ay){
    vec3 b=cross(n,t); float hn=dot(h,n),ht=dot(h,t)/ax,hb=dot(h,b)/ay; return exp(-(ht*ht+hb*hb)/(hn*hn))*sqrt(max(nl,0.)/max(nv,.08)); }
  const vec3 UP=vec3(0,0,1), ALONG=vec3(1,0,0);`;

/** Which parts of the live screen are to be left alone: windows that do not move,
 *  and what lies on the screen as a plain element. */
const LIVE = `uniform vec4 uFront[4],uInner[4]; uniform float uMoves[4]; uniform int uFrontCount; uniform float uFrontRound[4]; uniform vec4 uLie[${LIE}]; uniform int uLieCount; uniform float uDensity;
  vec2 pixel(){ return vec2(gl_FragCoord.x/uDensity,uRes.y-gl_FragCoord.y/uDensity); }
  bool isHidden(vec2 px){ for(int i=0;i<uFrontCount;i++){ vec4 r=uInner[i]; if(uMoves[i]>.5&&px.x>r.x&&px.y>r.y&&px.x<r.z&&px.y<r.w) return true; } return false; }
  bool isLive(vec2 px, out bool covered){
    covered=false;
    for(int i=0;i<uFrontCount;i++){ vec4 r=uFront[i]; if(rrect(px-r.xy-r.zw*.5,r.zw*.5,uFrontRound[i])<0.){ if(uMoves[i]>.5) covered=true; else return true; } }
    for(int i=0;i<uLieCount;i++){ vec4 r=uLie[i]; vec2 d=abs(px-r.xy)-r.zw*.5; if(max(d.x,d.y)<0.) return true; }
    return false;
  }`;

export class Silk implements Landing {
  private readonly gl: WebGL2RenderingContext;
  private readonly cast: Program;
  private readonly blur: Program;
  private readonly shade: Program;
  private readonly skin: Program;
  private readonly hang: Program;
  private readonly drop_: Program;
  private readonly haze: Program;
  private readonly under: Program;

  private readonly map: [number, number, number, number];
  private readonly soft: [Target, Target];
  private readonly high: Target;
  private readonly hazy: [Target, Target];
  private readonly grey: Target;
  private readonly meshes = new Map<string, Mesh>();

  private sheets: Sheet[] = [];
  private rings: Ring[] = [];
  private screen: Screen | null = null;
  private room: Room | null = null;
  private roomTextures = new Map<Pane | Wall, Texture>();
  private lying: readonly Lying[] = [];
  private readonly later = new Later();
  private changed = true;

  constructor(private readonly g: Gl) {
    const gl = (this.gl = g.gl);
    this.map = [-MARGIN.left, -MARGIN.top, g.W + MARGIN.left + MARGIN.right, g.H + MARGIN.top + MARGIN.bottom];
    const fine = Math.min(0.6, Math.sqrt(1.6e6 / (this.map[2] * this.map[3])));
    const w = Math.round(this.map[2] * fine);
    const h = Math.round(this.map[3] * fine);
    this.soft = [g.target(w, h, { mip: true }), g.target(w, h, { mip: true })];
    this.high = g.target(w, h, { float: true });
    this.hazy = [g.target(400, 300), g.target(400, 300)];
    this.grey = g.target(1, 1);
    g.onto(this.grey, 0.62, 0.62, 0.64, 1);
    g.to(null);

    this.cast = g.program(
      `${SURFACE}${LIGHT_GLSL} uniform vec4 uMap; out float vH;
       void main(){ vec4 p,pu,pv; vec3 l; surface(a,p,pu,pv,l); vH=p.z; vec2 q=(p.xy+SL*p.z-uMap.xy)/uMap.zw; gl_Position=vec4(q*2.-1.,0,1); }`,
      `in float vH; out vec4 o; uniform bool uHeight;
       void main(){ if(uHeight){ o=vec4(vH,0,0,1); return; } float h=max(vH,0.)+4.; vec4 k=vec4(4.,26.,95.,300.);
         o=vec4(1.-smoothstep(k.x,k.y,h),smoothstep(k.x,k.y,h)*(1.-smoothstep(k.y,k.z,h)),smoothstep(k.y,k.z,h)*(1.-smoothstep(k.z,k.w,h)),smoothstep(k.z,k.w,h)); }`,
    );
    this.blur = g.program(
      PASS,
      `in vec2 vUv; out vec4 o; uniform sampler2D uT; uniform vec2 uDir; uniform vec4 uSigma;
       void main(){ vec4 s=vec4(0); float t=0.; vec4 ld=max(log2(uSigma*.5),0.);
         for(int i=-6;i<=6;i++){ float x=float(i)*.5,w=exp(-.5*x*x); t+=w; vec2 d=uDir*x;
           s.r+=w*textureLod(uT,vUv+d*uSigma.r,ld.r).r; s.g+=w*textureLod(uT,vUv+d*uSigma.g,ld.g).g;
           s.b+=w*textureLod(uT,vUv+d*uSigma.b,ld.b).b; s.a+=w*textureLod(uT,vUv+d*uSigma.a,ld.a).a; }
         o=s/t; }`,
    );
    this.shade = g.program(QUAD, `${SHADOWS}${REST_GLSL} in vec2 vPx; out vec4 o; void main(){ o=vec4(TINT,1.)*shadeAt(vPx-vec2(1.5,2.)); }`);
    this.skin = g.program(
      SKIN,
      `${LIGHT_GLSL}${SHADOWS}${SHEEN} in vec3 vP,vN,vT; in vec2 vUv; in float vBent; out vec4 o; uniform sampler2D uItem,uAround; uniform vec3 uEye; uniform vec2 uSize; uniform float uAir;
       // The shadow it throws on itself: how high is what is above here, and the higher, the softer.
       float own(vec3 p, float bias){
         vec2 q=(p.xy+SL*p.z-uMap.xy)/uMap.zw; float up=0.,c=0.;
         for(int i=0;i<8;i++){ float a=float(i)*2.39996,r=sqrt((float(i)+.5)/8.)*9.; float h=texture(uHigh,q+vec2(cos(a),sin(a))*r/uMap.zw).r-p.z; if(h>bias){ up+=h; c+=1.; } }
         if(c<.5) return 0.;
         float rad=clamp(1.8+up/c*.14,1.8,15.),s=0.;
         for(int i=0;i<14;i++){ float a=float(i)*2.39996+1.,r=sqrt((float(i)+.5)/14.)*rad; s+=smoothstep(bias,bias+9.,texture(uHigh,q+vec2(cos(a),sin(a))*r/uMap.zw).r-p.z); }
         return s/14.*mix(1.,.72,smoothstep(20.,160.,up/c));
       }
       void main(){
         vec4 print=texture(uItem,vUv,-.5);
         if(uAir<=0.){ o=vec4(print.rgb,1.); return; }
         vec3 V=normalize(uEye-vP),n=normalize(vN),t=normalize(vT-n*dot(vT,n)); float side=dot(n,V)<0.?-1.:1.; n*=side; float k=vBent*side;
         vec3 al=toLin(print.rgb), mean=toLin(textureLod(uItem,vec2(.5),7.).rgb);
         // The wrong side is paler, the print only just comes through.
         if(side<0.) al=mix(mix(mean,al,.62),mean*.62+vec3(.36,.35,.34),.5);
         float nl=dot(n,LD), sh=own(vP,4.+6.*(1.-abs(n.z)))*uAir, lit=1.-sh, nv=abs(dot(n,V)), edge=1.-n.z;
         float sky=.5-.5*n.y; float dif=(max(nl,0.)*lit*.86+.05*max(nl,0.)+.30*(.55+.45*sky)*(.6+.4*n.z))/(LD.z*.91+.30*.775);
         float sd=dif*mix(1.,clamp(1.-9.*max(k,0.),.55,1.),uAir);
         vec3 col=al*mix(vec3(sd),vec3(sd)/(1.-.8*min(al,.95)*(1.-min(sd,1.))),step(sd,1.));
         // Light that comes through from the other side, and light from the desktop.
         col+=al*sqrt(al)*max(-nl,0.)*1.05*(1.-.6*sh);
         vec3 bounce=toLin(textureLod(uAround,clamp((vP.xy+n.xy*160.)/uRes,0.,1.),6.5).rgb); col+=bounce*edge*(.16+.30*pow(1.-nv,2.))*(.5+.5*al);
         vec3 h=normalize(LD+V), h0=normalize(LD+normalize(uEye-vec3(vP.xy,0))); float slub=.93+.14*vnoise(vec2(vUv.y*uSize.y*.42,vUv.x*uSize.x*.010));
         float s1=ward(n,t,h,nl,nv,.21,.60)-ward(UP,ALONG,h0,LD.z,1.,.21,.60), s2=ward(n,t,h,nl,nv,.44,.20)-ward(UP,ALONG,h0,LD.z,1.,.44,.20);
         vec3 dye=mean/max(max(mean.r,mean.g),max(mean.b,.02));
         col+=mix(vec3(1.,.97,.93),dye,.42)*max(s1*.85+s2*.35,0.)*slub*lit*mix(vec3(.40),vec3(.25),min(al,1.))*(.72+.9*sqrt(max(max(mean.r,mean.g),mean.b)))*smoothstep(0.,.06,edge+uAir*.02);
         col+=vec3(.9,.92,1.)*pow(1.-nv,4.)*.22*lit*uAir;
         // It has a hem, and off the screen it leaves room above white for its own light.
         vec2 near=vUv*uSize, far=uSize-near; float up=smoothstep(1.3,.2,min(near.x,near.y))*uAir, low=smoothstep(1.3,.2,min(far.x,far.y))*uAir;
         col=mix(col,col*1.12+.045,up*.8); col*=1.-.22*low*(1.-up); col*=mix(1.,.80,smoothstep(0.,.30,edge+vP.z/500.));
         o=vec4(toSrgb(col),1.);
       }`,
    );
    this.hang = g.program(
      SKIN,
      `${LIGHT_GLSL}${SHADOWS}${REST_GLSL}${SHEEN}${LAYER_GLSL}${LIVE} in vec3 vP,vN,vT; in vec2 vUv; in float vBent,vOff; out vec4 o;
       uniform vec3 uEye; uniform vec2 uCorner,uSize; uniform float uSheen,uRound; uniform bool uWindow;
       void main(){
         vec2 px=pixel(); if(isHidden(px)) discard;
         bool covered; bool live=isLive(px,covered);
         float shade=shadeAt(vP.xy+SL*clamp(vP.z,-24.,14.)-vec2(1.5,2.));
         float solid=covered?1.:smoothstep(.02,.15,vOff);
         if(uWindow){ if(live) discard; solid=1.; }
         else if(live||solid<=0.){ o=vec4(TINT,1.)*shade; return; }
         vec2 rest=vUv*uSize; vec3 c=layerAt(uCorner+rest,-.5);
         if(vOff>.01){
           vec3 al=toLin(c),n=normalize(vN),V=normalize(uEye-vP); float side=dot(n,V)<0.?-1.:1.; n*=side; vec3 t=normalize(vT-n*dot(vT,n));
           if(side<0.) al=al*.6+vec3(.085,.08,.11);
           float nl=dot(n,LD),nv=abs(dot(n,V)),e=1.-n.z; vec3 h=normalize(LD+V),h0=normalize(LD+normalize(uEye-vec3(vP.xy,0)));
           float dif=(max(nl,0.)*.90+.30*(.77-.22*n.y)*(.6+.4*n.z))/(LD.z*.90+.30*.77);
           vec3 col=al*mix(1.,dif,.92)*clamp(1.-max(vBent*side,0.)*30.,.6,1.)+al*max(-nl,0.)*.6;
           col+=(al*1.6+vec3(.10,.10,.13))*max(ward(n,t,h,nl,nv,.17,.32)-ward(UP,ALONG,h0,LD.z,1.,.17,.32),0.)*uSheen*smoothstep(0.,.04,e);
           c=toSrgb(col*mix(1.,.90,smoothstep(0.,.22,e)));
         }
         c=mix(c,TINT,shade);
         for(int i=0;i<uLieCount;i++) c=mix(c,TINT,restShade(px-uLie[i].xy,uLie[i].zw*.5));
         float a=solid; if(uWindow) a*=clamp(.5-rrect(rest-uSize*.5,uSize*.5,uRound)*uDensity,0.,1.);
         o=vec4(c,1.)*a+vec4(TINT,1.)*shade*(1.-solid);
       }`,
    );
    // The soft shadow under a window that has come off the wall. The live screen
    // has the system's own, so this one is only there as far as the window is up.
    this.drop_ = g.program(
      `${SURFACE}${LIGHT_GLSL} uniform vec4 uMap; out float vUp;
       void main(){ vec4 p,pu,pv; vec3 l; surface(a,p,pu,pv,l); vUp=smoothstep(0.,14.,abs(p.z)); vec2 q=(p.xy+SL*max(p.z,0.)+vec2(0,22)-uMap.xy)/uMap.zw; gl_Position=vec4(q*2.-1.,0,1); }`,
      `in float vUp; out vec4 o; uniform vec4 uWhich; void main(){ o=uWhich*vUp; }`,
    );
    this.haze = g.program(
      PASS,
      `in vec2 vUv; out vec4 o; uniform sampler2D uT; uniform vec2 uDir;
       void main(){ vec4 s=vec4(0); float t=0.; for(int i=-14;i<=14;i++){ float x=float(i),w=exp(-.5*x*x/20.25); t+=w; s+=w*texture(uT,vUv+uDir*x); } o=s/t; }`,
    );
    this.under = g.program(
      QUAD,
      `${SHADOWS}${LIVE} in vec2 vPx; out vec4 o; uniform sampler2D uT; uniform vec4 uWhich;
       void main(){ bool covered; if(isHidden(vPx)||isLive(vPx,covered)) discard; float s=dot(texture(uT,(vPx-uMap.xy)/uMap.zw),uWhich)*.42; o=vec4(vec3(12.,6.,40.)/255.*s*(1.-shadeAt(vPx)),s); }`,
    );
    gl.bindVertexArray(null);
  }

  // ----- what happens ---------------------------------------------------------

  see(screen: Screen | null) {
    if (screen === this.screen) return;
    for (const t of this.roomTextures.values()) this.g.drop(t);
    this.roomTextures.clear();
    this.screen = screen;
    this.room = screen && new Room(screen, this.g.W, this.g.H);
    // Air that began to move before there was anything to blow at.
    this.rings = this.rings.filter((r) => r.t < 0.1);
  }

  around(lying: readonly Lying[]) {
    this.lying = lying;
  }

  throw(t: Throw): Sheet {
    const sheet = new Sheet(this.g, t);
    sheet.step(t.late);
    this.sheets.push(sheet);
    return sheet;
  }

  lift(picture: Picture, at: Point, seed: number): Sheet {
    const sheet = new Sheet(this.g, { picture, at, seed, crowd: this.sheets.length });
    this.sheets.push(sheet);
    return sheet;
  }

  forget(body: Sheet) {
    this.sheets = this.sheets.filter((s) => s !== body);
    this.g.drop(body.texture);
    body.texture = null;
    this.changed = true;
  }

  leave(bodies: readonly Sheet[], door: Point, thrown?: Point) {
    bodies.forEach((body, i) => this.later.in((bodies.length - 1 - i) * APART, () => body.leave(door, 0.68, thrown)));
  }

  grab(body: Sheet, x: number, y: number) {
    body.grab(x, y);
  }

  drag(body: Sheet, x: number, y: number) {
    body.drag(x, y);
  }

  where(body: Sheet): Point {
    return body.place;
  }

  /** One corner of something that lies on the screen lets go. */
  slip(body: Sheet) {
    body.slip();
  }

  /** Something that hangs still is shown by somebody else from now on. */
  park(body: Sheet, parked: boolean) {
    body.parked = parked;
    this.changed = true;
  }

  /** Draws only this one, with its shadow. */
  portrait(body: Sheet) {
    const { sheets, room } = this;
    this.sheets = [body];
    this.room = null;
    this.changed = true;
    this.draw();
    this.sheets = sheets;
    this.room = room;
    this.changed = true;
  }

  drop(body: Sheet, to: Point, vx: number, vy: number) {
    body.drop(to, vx, vy);
  }

  private get shown(): Sheet[] {
    return this.sheets.filter((s) => !s.parked);
  }

  get bodies(): readonly Sheet[] {
    return this.sheets;
  }

  get busy(): boolean {
    return this.shown.length > 0 || this.using || this.rings.length > 0;
  }

  get using(): boolean {
    return this.room?.awake ?? false;
  }

  reset() {
    for (const s of this.sheets) this.g.drop(s.texture);
    this.sheets = [];
    this.rings = [];
    this.later.clear();
    this.see(null);
    this.changed = true;
  }

  step(dt: number) {
    this.later.step(dt);
    for (const s of this.sheets) {
      s.step(dt);
      if (s.ring) this.rings.push(s.ring);
      s.ring = null;
    }
    for (const r of this.rings) r.t += dt;
    this.rings = this.rings.filter((r) => r.t < 0.9);
    if (this.room) {
      const wakes = this.sheets.map((s) => s.wake).filter((w): w is Wake => w !== null);
      const weights = [
        ...this.sheets.map((s) => ({ home: s.home, width: s.picture.width, height: s.picture.height, press: s.press })),
        ...this.lying.map((l) => ({ home: l.at, width: l.picture.width, height: l.picture.height, press: 1 })),
      ];
      this.room.step(dt, wakes, this.rings, weights);
    }
    for (const s of this.sheets.filter((s) => s.gone)) this.forget(s);
  }

  // ----- drawing --------------------------------------------------------------

  /** The points of a cloth, on the graphics card. */
  private send(cloth: Weave, at: Texture | null | undefined): Texture {
    const texture = at ?? this.g.numbers(cloth.tw, cloth.th);
    this.g.write(texture, cloth.pack());
    return texture;
  }

  /** A grid with `fine` squares for each cell of the cloth. */
  private grid(cloth: Weave, fine: number): Mesh {
    const { nx, ny } = cloth;
    const key = `${nx} ${ny} ${fine}`;
    const known = this.meshes.get(key);
    if (known) return known;
    const w = nx * fine;
    const h = ny * fine;
    const at = new Float32Array((w + 1) * (h + 1) * 2);
    const index = new Uint32Array(w * h * 6);
    let o = 0;
    for (let j = 0; j <= h; j++) {
      for (let i = 0; i <= w; i++) {
        at[o++] = i / fine;
        at[o++] = j / fine;
      }
    }
    o = 0;
    for (let j = 0; j < h; j++) {
      for (let i = 0; i < w; i++) {
        const k = j * (w + 1) + i;
        index.set([k, k + 1, k + w + 1, k + 1, k + w + 2, k + w + 1], o);
        o += 6;
      }
    }
    const mesh = this.g.mesh({ a: [2, at] }, index, this.skin);
    this.meshes.set(key, mesh);
    return mesh;
  }

  /** The part of the map the sheets and their shadows are on, in CSS pixels. */
  private bounds(): [number, number, number, number] {
    let left = 1e9;
    let top = 1e9;
    let right = -1e9;
    let bottom = -1e9;
    for (const { cloth } of this.shown) {
      const { X, Y, Z, n } = cloth;
      for (let k = 0; k < n; k++) {
        const x = X[k] + SLANT[0] * Z[k];
        const y = Y[k] + SLANT[1] * Z[k];
        if (x < left) left = x;
        if (x > right) right = x;
        if (y < top) top = y;
        if (y > bottom) bottom = y;
      }
    }
    return [left, top, right, bottom];
  }

  /** Works out the shadows of the sheets, before the frame itself is begun. */
  private castShadows() {
    const { g, gl, map, soft, high } = this;
    const sheets = this.shown;
    const fresh = sheets.some((s) => s.moved || !s.texture);
    for (const s of sheets) {
      if (s.moved || !s.texture) s.texture = this.send(s.cloth, s.texture);
      s.moved = false;
    }
    if (!fresh && !this.changed) return;
    this.changed = false;
    const [w, h] = [high.w, high.h];
    g.blend("max");
    for (const [target, height] of [
      [soft[0], false],
      [high, true],
    ] as const) {
      g.onto(target, height ? -500 : 0);
      for (const s of sheets) {
        this.cast.use({ uP: s.texture as Texture, uN: [s.cloth.nx, s.cloth.ny], uMap: map, uHeight: height });
        this.grid(s.cloth, 2).draw();
      }
    }
    g.blend(null);
    const texels = w / map[2];
    const sigma = [2.6, 9, 26, 62].map((v) => v * texels);
    const spread = 3 * sigma[3];
    const [left, top, right, bottom] = this.bounds().map((v, i) => (v - map[i % 2]) * texels);
    const cut = (x0: number, y0: number, x1: number, y1: number) => {
      const a = Math.round(clamp(x0, 0, w));
      const b = Math.round(clamp(y0, 0, h));
      gl.scissor(a, b, Math.max(0, Math.round(clamp(x1, 0, w)) - a), Math.max(0, Math.round(clamp(y1, 0, h)) - b));
    };
    soft[0].mip();
    g.onto(soft[1]);
    gl.enable(gl.SCISSOR_TEST);
    cut(left - spread, top - 4, right + spread, bottom + 4);
    this.blur.use({ uT: soft[0], uDir: [1 / w, 0], uSigma: sigma });
    g.fill();
    gl.disable(gl.SCISSOR_TEST);
    soft[1].mip();
    g.to(soft[0]);
    gl.enable(gl.SCISSOR_TEST);
    cut(left - spread, top - spread, right + spread, bottom + spread);
    this.blur.use({ uT: soft[1], uDir: [0, 1 / h], uSigma: sigma });
    g.fill();
    gl.disable(gl.SCISSOR_TEST);
  }

  /** The shadows of the windows, one colour channel each. */
  private castPanes(room: Room) {
    const { g, map, hazy } = this;
    for (const p of [room.wall, ...room.panes]) {
      if (!p.moved && this.roomTextures.has(p)) continue;
      this.roomTextures.set(p, this.send(p.cloth, this.roomTextures.get(p)));
      p.moved = false;
    }
    g.blend("max");
    g.onto(hazy[0]);
    room.panes.forEach((p, i) => {
      if (!p.awake) return;
      this.drop_.use({ uP: this.roomTextures.get(p) as Texture, uN: [p.cloth.nx, p.cloth.ny], uMap: map, uWhich: which(i) });
      this.grid(p.cloth, 1).draw();
    });
    g.blend(null);
    // About 23 pixels wide, whatever the size of the screen.
    const s = 23 / 4.5 / map[2];
    const t = 23 / 4.5 / map[3];
    g.to(hazy[1]);
    this.haze.use({ uT: hazy[0], uDir: [s, 0] });
    g.fill();
    g.to(hazy[0]);
    this.haze.use({ uT: hazy[1], uDir: [0, t] });
    g.fill();
  }

  draw() {
    const { g, gl, map, room, screen, soft, high } = this;
    const moving = Boolean(room?.awake);
    const sheets = this.shown;
    if (sheets.length || this.changed) this.castShadows();
    if (moving && room) {
      screen?.paint(NOTHING);
      this.castPanes(room);
    }
    if (!sheets.length && !moving) return;

    const proj = g.proj(true);
    const shadows: Values = { uMap: map, uSoft: soft[0], uHigh: high };
    const shape = (c: Weave, texture: Texture): Values => ({
      uP: texture,
      uN: [c.nx, c.ny],
      uCell: [c.lx, c.ly],
      uSize: [c.w, c.h],
      uProj: proj,
      uEye: g.eyeAt,
    });
    g.to(null);
    g.blend("over");
    gl.depthFunc(gl.LESS);
    if (moving && room && screen) this.drawRoom(room, screen, shadows, shape);
    else {
      const [left, top, right, bottom] = this.bounds();
      this.shade.use(shadows);
      g.fillInside(left - 200, top - 200, right + 200, bottom + 200);
    }
    gl.enable(gl.DEPTH_TEST);
    // The top one first: what is hidden under it then costs nothing.
    [...sheets].reverse().forEach((s, i) => {
      this.skin.use({ ...shadows, ...shape(s.cloth, s.texture as Texture), uBehind: i * LAYER, uItem: s.picture, uAround: screen?.desk ?? this.grey, uCrease: s.creased, uAir: s.airy });
      // Every 3 or 4 pixels a corner is enough for a round fold.
      this.grid(s.cloth, s.cloth.lx < 9 ? 2 : 3).draw();
    });
    gl.disable(gl.DEPTH_TEST);
    g.blend(null);
  }

  private drawRoom(room: Room, screen: Screen, shadows: Values, shape: (c: Weave, texture: Texture) => Values) {
    const { g, gl } = this;
    const near = this.lying.slice(-LIE);
    const lie = new Float32Array(LIE * 4);
    near.forEach((l, i) => lie.set([l.at.x, l.at.y, l.picture.width, l.picture.height], i * 4));
    const live = (from: number): Values => {
      const { rects, round, moves, inner, count } = room.infront(from, g.eye);
      return { uFront: rects, uInner: inner, uMoves: moves, uFrontCount: count, uFrontRound: round, uLie: lie, uLieCount: near.length, uDensity: g.canvas.width / g.W };
    };
    [room.wall, ...room.panes].forEach((p, i) => {
      const window = i > 0;
      if (window && !p.awake) return;
      if (window) {
        // It covers most of its own shadow.
        this.under.use({ ...shadows, ...live(i - 1), uT: this.hazy[0], uWhich: which(i - 1) });
        g.fillInside(...(p as Pane).reach(90));
      }
      // Each on top of the last, whatever its folds do. Only the cloth itself can
      // be in front of or behind itself.
      gl.enable(gl.DEPTH_TEST);
      gl.clear(gl.DEPTH_BUFFER_BIT);
      const { x, y, round } = p.layer.rect;
      this.hang.use({
        ...shadows,
        ...shape(p.cloth, this.roomTextures.get(p) as Texture),
        ...screen.of(p.layer, (window) => room.edge(window)),
        ...live(i),
        uCorner: [x, y],
        uRound: round,
        uWindow: window,
        uBehind: 0,
        uCrease: 0,
        uSheen: window ? 0.85 : 0.2,
      });
      this.grid(p.cloth, 2).draw();
      gl.disable(gl.DEPTH_TEST);
    });
    gl.clear(gl.DEPTH_BUFFER_BIT);
  }
}

const which = (i: number) => [0, 1, 2, 3].map((k) => (k === i ? 1 : 0));
