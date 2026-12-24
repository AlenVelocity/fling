// Flock: small tiles lift off the desktop along the way of the throw, roll over
// each other like birds, and turn round once more where the thing lands. What
// they have on their backs is the picture.
//
// Every tile works out for itself where it is, on the graphics card, from the
// time alone. Without a still of the screen the tiles have Fling's yellow on the
// front instead of the desktop, and grow out of nothing and back into it.

import { QUAD, Spring, clamp, smooth, type Gl, type Program, type Target } from "./gl";
import { APART, LIGHT_GLSL, Later, REST_GLSL, type Body, type Landing, type Lying, type Picture, type Point, type Throw } from "./landing";
import type { Screen } from "./screen";

/** The side of a tile. It is stretched a little so that a whole number of them
 *  makes the picture. */
const TILE = 6.4;
/** After this long every tile lies flat. */
const FLAT = 1.36;
/** From here on it can be read, only the last corner is still turning. */
const READABLE = 1.18;
/** How long the last tile takes to be gone. */
const LEAVES = 0.83;
/** Only this many at a time draw birds along their way. The others rise where
 *  they land. */
const WAKES = 2;

const TILES = `
uniform mat4 uProj;
uniform vec2 uFrom,uTo,uAt,uAway,uSize,uCells,uLag;
uniform ivec2 uFirst; uniform int uColumns;
uniform float uPower,uSeed,uAge,uExit,uLift,uSeen;
uniform bool uShadow,uCore;
out vec2 vLocal,vDesk,vItem;
flat out vec4 vLight;   // brightness, gleam, how far from flat, height
flat out float vBack,vSolid;
const vec4 NOWHERE=vec4(2,2,2,1);
void main(){
  vec2 cell=vec2(gl_InstanceID%uColumns,gl_InstanceID/uColumns)+vec2(uFirst);
  vec2 pitch=uSize/uCells;
  vec2 uv=(cell+.5)/uCells, q=uv-.5, offset=q*uSize, home=uTo+offset;
  bool core=all(lessThan(abs(q),vec2(.5)));

  // Where it is along the way of the throw, and how far to the side.
  vec2 axis=normalize(uTo-uFrom), side=vec2(-axis.y,axis.x);
  float reach=length(uTo-uFrom), along=dot(offset,axis), across=dot(offset,side);
  float lane=clamp(1.+along/reach,0.,1.);
  float width=195.+uPower*325.;
  float radius=length(vec2(across,max(along,0.)))/width;
  if(!core&&(radius>1.15||any(lessThan(home,vec2(-5)))||any(greaterThan(home,uRes+5.)))){ gl_Position=NOWHERE; return; }

  vec2 rnd=hash2(cell+uSeed)-.5;
  float eddy=vnoise(cell*.076+uSeed)-.5;
  float ripple=sin(cell.x*.22+cell.y*.13+uSeed);
  float start=.24*lane+.00023*max(along,0.)+.085*radius+.065*eddy+.025*rnd.x;
  float end=core ? 1.035+.31*q.x+.14*q.y+.094*eddy+.044*rnd.y
                 : .64+.36*lane+.13*across/width+.11*eddy+.04*rnd.y;
  float t=clamp((uAge-start)/(end-start),0.,1.);
  // The wake thins out toward its edge.
  float amp=core?1.:1.-smoothstep(.48,1.03,radius+.19*eddy+.09*rnd.y);
  if(t<=0.||(!core&&(t>=1.||amp<.001))){ gl_Position=NOWHERE; return; }
  float leaves=clamp((uExit-.29*uv.x-.09*(1.-uv.y)-.048*eddy-.02*rnd.x)/.395,0.,1.);
  if(core&&leaves>=1.){ gl_Position=NOWHERE; return; }

  float arch=sin(PI*t), fly=arch*arch*amp;
  float phase=6.28*t+3.1*lane+uSeed*.17;
  float strength=.36+.64*uPower;
  vec2 pos=home;
  float z,angle,bank,twist;
  if(!core){
    // The two banks of the wake roll inwards, then unspool along the throw.
    float s=across/width;
    float bend=sin(5.8*lane-5.4*t+1.9*s);
    float curl=phase+3.7*s+eddy*.55;
    pos+=fly*(axis*(160.*strength+85.*cos(curl)+eddy*43.)
             +side*(-across*.65+width*(.39*bend+.19*sin(curl)))
             +(rnd*16.+eddy*35.)*strength);
    z=fly*strength*(164.+86.*cos(curl)+eddy*54.+rnd.x*36.);
    angle=6.283185*smoothstep(.08,.89,t)+fly*(eddy+.82*rnd.y+.45*ripple);
    if(amp<.36) angle=arch*amp*3.6;
    bank=fly*(1.1*bend+.75*eddy+.48*rnd.x);
    twist=fly*(curl*.35+rnd.x);
  }else{
    // A banked fold runs across the picture, crest first.
    float fold=5.*q.y+3.*q.x-6.*t;
    float drift=fly*strength*(1.-.72*smoothstep(.48,.86,t));
    float loose=1.-smoothstep(.38,.81,t);
    pos+=drift*(side*(108.*sin(5.7*t)+87.*sin(fold)*loose)
               +axis*(68.-82.*cos(5.*t)+45.*q.x)
               +loose*(rnd*38.+eddy*78.-offset*.34));
    z=drift*(194.+62.*cos(fold)+loose*(rnd.y*52.+eddy*60.));
    angle=PI*smoothstep(.06,.59,t)+fly*(.36*sin(fold)+loose*(eddy+.95*rnd.y));
    bank=fly*(.54*cos(fold)+loose*(.55*rnd.x+eddy));
    twist=fly*(-.36+loose*(.9*sin(phase+across*.005)+.48*rnd.y));
    // Held, it hangs from the hand like a net. Leaving, it peels off tile by tile
    // and every one turns back into what it lies on.
    float peel=pow(max(0.,sin(PI*leaves)),1.6);
    float gone=smoothstep(.05,.99,leaves);
    float tug=uLift*(.72+.22*cos(q.x*5.+q.y*3.)+.1*eddy);
    pos+=uAt-uTo-(1.-gone)*uLag*(.28*q.y+.23*q.x+.09*eddy)+gone*uAway;
    pos+=peel*vec2(115.+78.*sin(4.*leaves+q.y*4.),-80.+eddy*84.+rnd.y*33.);
    z+=(1.-gone)*tug*44.+peel*(142.+65.*cos(q.y*5.+leaves*4.)+rnd.x*38.);
    angle+=PI*smoothstep(.07,.88,leaves)+tug*.21*sin(q.x*6.+uTime*3.);
    bank+=peel*(q.y*1.9+eddy+rnd.y)+tug*.24*cos(q.y*5.+uTime*3.);
    twist+=peel*(1.+eddy+rnd.x);
    fly=max(fly,max(peel,tug*.48));
  }

  vec3 X=vec3(cos(angle),0.,sin(angle)), Y=vec3(0,1,0);
  X.yz=rot(bank)*X.yz; Y.yz=rot(bank)*Y.yz;
  X.xy=rot(twist)*X.xy; Y.xy=rot(twist)*Y.xy;
  vec3 N=cross(X,Y), V=normalize(vec3(uRes*.5-pos,uEye-z));
  vBack=step(dot(N,V),0.);
  N*=1.-2.*vBack;
  float up=smoothstep(0.,.15,fly);
  float gleam=pow(max(0.,dot(N,normalize(LD+V))),48.);
  vLight=vec4(mix(1.,.49+.72*max(0.,dot(N,LD)),up),up*(.61*gleam+.11*pow(1.-abs(dot(N,V)),3.)),up,z);

  // Nothing on the desktop to be a tile of: it comes out of nothing.
  float size=core?smoothstep(0.,.2,t)*(1.-smoothstep(.5,1.,leaves)):smoothstep(0.,.3,fly);
  size=mix(size,1.,uSeen);
  if(size<=0.){ gl_Position=NOWHERE; return; }

  // Nine corners: the face, and after it the two edges that can be seen.
  const int corners[9]=int[9](0,1,2,3,2,3,3,1,1);
  int i=gl_VertexID, corner=corners[i];
  vLocal=(vec2(corner&1,corner>>1)-.5)*vec2(dot(X,V)<0.?-1.:1.,dot(Y,V)<0.?-1.:1.);
  if(i>=4) vLight.xy=vec2(.38,.025);
  vec2 d=vLocal*pitch;
  vDesk=((leaves>0.?uAt+uAway+offset:home)+d)/uRes;
  vItem=(core?uv:vec2(.5+across/(width*2.5),.89-.78*lane))+vLocal*vec2(-1,1)/uCells;
  vec3 P=vec3(pos,z)+(X*d.x+Y*d.y)*(1.-.048*up)*size;
  if(i==4||i==5||i==7) P-=N*.66*up;

  if(uShadow){
    // Flat tiles throw none: the shadow of a thing at rest takes over from them.
    vSolid=up*size;
    vec2 q=P.xy+vec2(.42,.62)*P.z*.64+vec2(3,6)*vSolid;
    gl_Position=vec4(q/uRes*2.-1.,0,1);
  }else{
    vSolid=1.;
    gl_Position=uProj*vec4(P,1);
    // One that has not left the desktop yet is under whatever lands there first.
    if(core&&vBack<.5) gl_Position.z-=2e-5*gl_Position.w;
  }
}`;

/** Fling's yellow. */
const FRONT = [1, 0.824, 0.122] as const;

export class Tiles implements Body {
  readonly picture: Picture;
  home: Point;
  readonly from: Point;
  /** Where the tiles rose, which is where they were thrown to. */
  readonly rose: Point;
  readonly power: number;
  readonly seed: number;
  readonly wake: boolean;
  age = 0;
  exit = -1;
  gone = false;
  held: Point | null = null;
  /** Where they are blown to while they leave. */
  away: Point = { x: 0, y: 0 };
  /** How much of the desktop is on them, from yellow to all of it. */
  seen = 0;
  readonly x: Spring;
  readonly y: Spring;
  readonly h = new Spring();
  private back = false;

  constructor(t: { picture: Picture; from: Point; to: Point; power: number; seed: number; wake: boolean }) {
    this.picture = t.picture;
    this.home = t.to;
    this.rose = t.to;
    this.from = t.from;
    this.power = t.power;
    this.seed = t.seed % 89;
    this.wake = t.wake;
    this.x = new Spring(t.to.x);
    this.y = new Spring(t.to.y);
  }

  get landed(): boolean {
    return this.age >= READABLE && this.exit < 0;
  }

  get still(): boolean {
    const { x, y, h, home } = this;
    const near = Math.abs(x.x - home.x) + Math.abs(y.x - home.y) + Math.abs(x.v) * 0.05 + Math.abs(y.v) * 0.05;
    return this.age >= FLAT && this.exit < 0 && !this.held && near < 0.12 && h.x < 0.004;
  }

  /** How much of the shadow of a thing at rest there is. */
  get rests(): number {
    return smooth(0.95, FLAT, this.age) * (1 - smooth(0, 0.3, this.exit)) * (1 - smooth(0, 0.4, this.h.x));
  }

  step(dt: number, screen: boolean) {
    this.seen = clamp(this.seen + (screen ? dt : -dt) / 0.1);
    this.age += this.back ? -dt * 1.9 : dt;
    if (this.exit >= 0) this.exit += dt;
    for (const s of [this.x, this.y, this.h]) s.step(dt);
    if (this.still) {
      // Exactly there, or the plain element would be a hair beside it.
      this.x.x = this.home.x;
      this.y.x = this.home.y;
      this.x.v = this.y.v = this.h.x = this.h.v = 0;
    }
    this.gone = this.age < 0 || this.exit > LEAVES;
  }

  leave(thrown?: Point) {
    if (this.exit >= 0 || this.back) return;
    this.held = null;
    this.h.to = 0;
    if (this.age < FLAT) this.back = true;
    else this.exit = 0;
    this.x.to = this.x.x;
    this.y.to = this.y.x;
    if (thrown) this.away = { x: thrown.x * 0.42, y: thrown.y * 0.42 };
  }
}

export class Flock implements Landing {
  private readonly tiles: Program;
  private readonly shade: Program;
  private readonly rest: Program;
  private readonly mask: Target;
  private flocks: Tiles[] = [];
  private screen: Screen | null = null;
  private lying: readonly Lying[] = [];
  private readonly later = new Later();

  constructor(private readonly g: Gl) {
    this.tiles = g.program(
      `uniform float uEye;${LIGHT_GLSL}${TILES}`,
      `uniform sampler2D uDesk,uItem; uniform bool uShadow; uniform float uSeen; uniform vec3 uFront;
       in vec2 vLocal,vDesk,vItem; flat in vec4 vLight; flat in float vBack,vSolid; out vec4 o;
       void main(){
         if(uShadow){ float high=smoothstep(4.,100.,vLight.w); o=vec4(1.-high,high,0.,1.)*vSolid; return; }
         vec4 c;
         if(vBack>.5){ c=texture(uItem,vItem); if(c.a<.005) discard; }
         else c=vec4(mix(uFront,texture(uDesk,vDesk).rgb,uSeen),1.);
         vec2 bevel=smoothstep(vec2(.365),vec2(.5),abs(vLocal));
         float rim=dot(bevel*sign(vLocal),vec2(-.11,-.16));
         o=vec4(c.rgb*vLight.x+c.a*(vLight.y+rim*vLight.z),c.a);
       }`,
    );
    this.shade = g.program(
      QUAD,
      `in vec2 vUv; uniform sampler2D uMask; out vec4 o;
       void main(){ o=vec4(.025,.018,.055,1.)*(.19*textureLod(uMask,vUv,.3).r+.16*textureLod(uMask,vUv,2.45).r+.31*textureLod(uMask,vUv,3.85).g); }`,
    );
    this.rest = g.program(QUAD, `${REST_GLSL} in vec2 vPx; out vec4 o; uniform vec4 uRect; uniform float uK; void main(){ o=vec4(TINT,1.)*restShade(vPx-uRect.xy,uRect.zw*.5)*uK; }`);
    // About three pixels of the screen to one of the mask, as on the drawing board.
    const k = Math.max(3.1, g.W / 800);
    this.mask = g.target(Math.round(g.W / k), Math.round(g.H / k), { mip: true });
  }

  see(screen: Screen | null) {
    this.screen = screen;
  }

  around(lying: readonly Lying[]) {
    this.lying = lying;
  }

  throw(t: Throw): Tiles {
    const wake = this.flocks.filter((f) => f.wake && f.age < FLAT).length < WAKES;
    const flock = new Tiles({ ...t, wake });
    flock.age = t.late;
    flock.seen = this.screen ? 1 : 0;
    this.flocks.push(flock);
    return flock;
  }

  lift(picture: Picture, at: Point, seed: number): Tiles {
    const flock = new Tiles({ picture, from: { x: this.g.W / 2, y: this.g.H + 300 }, to: at, power: 0.6, seed, wake: false });
    flock.age = 10;
    this.flocks.push(flock);
    return flock;
  }

  forget(body: Tiles) {
    this.flocks = this.flocks.filter((f) => f !== body);
  }

  leave(bodies: readonly Tiles[], _door: Point, thrown?: Point) {
    bodies.forEach((body, i) => this.later.in((bodies.length - 1 - i) * APART, () => body.leave(thrown)));
  }

  grab(body: Tiles, x: number, y: number) {
    body.held = { x: x - body.x.x, y: y - body.y.x };
    body.h.to = 1;
  }

  drag(body: Tiles, x: number, y: number) {
    if (!body.held) return;
    body.x.to = x - body.held.x;
    body.y.to = y - body.held.y;
  }

  where(body: Tiles): Point {
    return { x: body.x.x, y: body.y.x };
  }

  drop(body: Tiles, to: Point, _vx: number, _vy: number) {
    body.held = null;
    body.h.to = 0;
    body.home = to;
    body.x.to = to.x;
    body.y.to = to.y;
  }

  get bodies(): readonly Tiles[] {
    return this.flocks;
  }

  get busy(): boolean {
    return this.flocks.length > 0;
  }

  get using(): boolean {
    return this.screen !== null && this.flocks.some((f) => f.age < FLAT || f.exit >= 0);
  }

  reset() {
    this.later.clear();
    this.flocks = [];
    this.screen = null;
  }

  step(dt: number) {
    this.later.step(dt);
    for (const f of this.flocks) f.step(dt, this.screen !== null);
    this.flocks = this.flocks.filter((f) => !f.gone);
  }

  /** The tiles that have anything to do with a flock: the picture alone, or
   *  everything around the way it takes. */
  private patch(f: Tiles, cells: [number, number]) {
    const { W, H } = this.g;
    const { picture, rose, from, power } = f;
    if (!f.wake || f.age >= FLAT) return { first: [0, 0], columns: cells[0], count: cells[0] * cells[1] };
    const pitch = [picture.width / cells[0], picture.height / cells[1]];
    const wide = 1.15 * (195 + power * 325);
    const corner = [rose.x - picture.width / 2, rose.y - picture.height / 2];
    const low = [Math.max(-5, Math.min(from.x, rose.x) - wide), Math.max(-5, rose.y - Math.max(wide, picture.height / 2))];
    const high = [Math.min(W + 5, Math.max(from.x, rose.x) + wide), H + 5];
    const first = [0, 1].map((i) => Math.min(0, Math.ceil((low[i] - corner[i]) / pitch[i] - 0.5)));
    const last = [0, 1].map((i) => Math.max(cells[i], Math.floor((high[i] - corner[i]) / pitch[i] + 0.5)));
    const columns = last[0] - first[0];
    return { first, columns, count: columns * (last[1] - first[1]) };
  }

  draw() {
    const { g, screen } = this;
    const { gl } = g;
    if (this.flocks.length === 0) return;
    // Tiles that rise from a thing that lies there have that thing on them.
    screen?.paint(this.lying);
    const all = this.flocks.map((f) => {
      const { picture, x, y, away } = f;
      const cells: [number, number] = [Math.max(1, Math.round(picture.width / TILE)), Math.max(1, Math.round(picture.height / TILE))];
      const { first, columns, count } = this.patch(f, cells);
      const flat = count === cells[0] * cells[1] && f.still;
      const values = {
        uProj: g.proj(),
        uEye: g.eye,
        uFrom: [f.from.x, f.from.y],
        uTo: [f.rose.x, f.rose.y],
        uAt: [x.x, y.x],
        uAway: [away.x, away.y],
        uLag: [x.v * 0.045, y.v * 0.045],
        uSize: [picture.width, picture.height],
        uCells: cells,
        uFirst: first,
        uColumns: columns,
        uPower: f.power,
        uSeed: f.seed,
        uAge: f.age,
        uExit: f.exit,
        uLift: f.h.x,
        uSeen: f.seen,
        uFront: g.colour(...FRONT),
        uDesk: screen?.desk ?? picture,
        uItem: picture,
      };
      return { f, values, count, flat };
    });
    const tiles = (shadow: boolean) => {
      for (const { values, count, flat } of all) {
        if (shadow && flat) continue;
        this.tiles.use({ ...values, uShadow: shadow });
        g.instances(shadow || flat ? 4 : 9, count);
      }
    };

    g.onto(this.mask);
    g.blend("over");
    tiles(true);
    g.to(null);
    this.mask.mip();
    this.shade.use({ uMask: this.mask });
    g.fill();
    for (const { f } of all) {
      const k = f.rests;
      if (k <= 0) continue;
      const { width, height } = f.picture;
      this.rest.use({ uRect: [f.x.x, f.y.x, width, height], uK: k });
      g.fillInside(f.x.x - width / 2 - 14, f.y.x - height / 2 - 14, f.x.x + width / 2 + 14, f.y.x + height / 2 + 14);
    }

    gl.enable(gl.DEPTH_TEST);
    gl.depthFunc(gl.GEQUAL);
    gl.clearDepth(0);
    gl.clear(gl.DEPTH_BUFFER_BIT);
    tiles(false);
    gl.disable(gl.DEPTH_TEST);
    gl.clearDepth(1);
    gl.depthFunc(gl.LESS);
    g.blend(null);
  }
}
