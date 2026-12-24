// What the table looks like: the wallpaper, the windows on it as thick slabs, and
// the boards that are thrown among them.

import { LIGHT_GLSL, REST_GLSL } from "./landing";
import { LAYER_GLSL } from "./screen";

/** At most this many throw a shadow at a time. */
export const CASTERS = 14;
/** At most this many places where the live screen must not show. */
export const HIDDEN = 24;

/** The shadows of slabs that stand anywhere in the air at any angle: from the
 *  point back along the light to the plane of each, and there the soft box of its
 *  outline. The further off it is, the softer. */
const SHADE = `${LIGHT_GLSL}
uniform int uN;
uniform vec4 uC[${CASTERS}]; uniform vec3 uX[${CASTERS}],uY[${CASTERS}],uZ[${CASTERS}],uH[${CASTERS}]; // middle and order, its axes, half its size and how dark
float shade(vec3 p, float order){
  float s=1.;
  for(int i=0;i<uN;i++){
    float dn=dot(LD,uZ[i]); if(abs(dn)<.04) dn=.04*sign(dn+1e-5);
    // A slab that this lies in front of, seen from the light, does not darken it. A
    // little of that is only one thing pressed into another.
    float t=dot(uC[i].xyz-p,uZ[i])/dn, on=smoothstep(-60.,-20.,t);
    // Something further down has to be well above this to darken it.
    if(uC[i].w<=order+.001) on=smoothstep(8.,36.,t);
    if(on<=0.) continue;
    t=max(t,0.); float big=min(uH[i].x,uH[i].y), base=min(22.5,big*.34), soft=base+t*.17;
    vec3 h=p+LD*t-uC[i].xyz; vec2 q=vec2(dot(h,uX[i]),dot(h,uY[i])-base*uY[i].y);
    if(any(greaterThan(abs(q),uH[i].xy+soft*3.2))) continue;
    s*=1.-on*uH[i].z*mix(1.,.86,smoothstep(0.,300.,t))*boxShadow(q,uH[i].xy,soft)*min(1.,big*big*3.6/(soft*soft));
  }
  return sqrt(s);
}
// The same whether it falls on something drawn here or on the live screen, which
// can only be covered with a little of a dark colour.
const vec3 DUSK=vec3(.09,.06,.18);
vec3 dim(vec3 c, float s){ return c*s+DUSK*(1.-s); }
`;

/** One big soft window, up on the left. */
const ROOM = `
float room(vec3 r){
  vec3 X=normalize(cross(vec3(0,-1,0),LD)), Y=cross(LD,X); float z=dot(r,LD); if(z<=0.) return 0.;
  vec2 p=rot(.25)*(vec2(dot(r,X),dot(r,Y))/z), a=smoothstep(vec2(.62,.34),vec2(.30,.12),abs(p)); return a.x*a.y;
}`;

/** Everything that lies flat under it all: shadows on the live screen, and the
 *  wallpaper itself only where a window has left it, or where it ripples. Without
 *  any windows on it, it jumps itself. */
export const TABLE = `${LAYER_GLSL}${SHADE}
in vec2 vPx; out vec4 o;
uniform vec3 uEye,uAt,uAx,uAy,uAz; uniform bool uMoves; uniform vec4 uShock;
uniform vec4 uHide[${HIDDEN}]; uniform int uHideCount; uniform float uDrawn[6]; uniform bool uSeen;
void main(){
  vec3 w=vec3(vPx,0.); vec2 px=vPx;
  if(uMoves){ vec3 d=w-uEye; w=uEye+d*(dot(uAt-uEye,uAz)/dot(d,uAz)); px=uRes*.5+vec2(dot(w-uAt,uAx),dot(w-uAt,uAy)); }
  // Asked for before anything branches, or it would be wrong along the edges.
  vec2 ux=dFdx(px)/uRes, uy=dFdy(px)/uRes;
  float s=shade(w,0.); vec4 dark=vec4(DUSK,1.)*(1.-s);
  if(!uSeen){ o=dark; return; }
  // The ring that runs out from where it hit.
  vec2 d=px-uShock.xy; float r=length(d), x=(r-uShock.z)/70., y=(r-uShock.z+120.)/60., ring=exp(-x*x)*uShock.w, push=ring-.5*exp(-y*y)*uShock.w; vec2 dir=d/max(r,1.);
  float lit=dot(dir,vec2(-.42,-.62))*-.0017*x*ring; bool opaque=uMoves||abs(push)>.12||abs(lit)>.003;
  for(int i=0;i<uOverCount;i++){ vec4 b=uOver[i]; if(uDrawn[i]<.5&&all(lessThan(abs(px-b.xy-b.zw*.5),b.zw*.5))){ opaque=uMoves; push=0.; lit=0.; } }
  for(int i=0;i<uHideCount;i++){ vec4 b=uHide[i]; if(all(lessThan(abs(px-b.xy-b.zw*.5),b.zw*.5))) opaque=true; }
  if(!opaque){ o=dark; return; }
  vec2 at=px-dir*push; vec3 c=coveredAt(at)?guessAt(at/uRes):textureGrad(uDesk,at/uRes,ux,uy).rgb;
  c*=sqrt(1.+clamp(lit,-.5,.7));
  if(uMoves) c*=sqrt(clamp(.4+.6*dot(uAz,LD)/LD.z,.2,1.4));
  o=vec4(dim(c,s),1.);
}`;

/** A slab with round corners: its corners are pushed out to its size here. */
export const SLAB = {
  vertex: `in vec3 aP,aN; uniform mat4 uProj; uniform vec3 uAt,uAx,uAy,uAz; uniform vec2 uHalf; uniform float uR,uThick;
    out vec3 vN,vW; out vec2 vQ; out float vFace;
    void main(){
      vec2 q=length(aP.xy)<.001?vec2(0):sign(aP.xy)*(uHalf-uR)+aP.xy*uR; float z=(aP.z-1.)*uThick;
      vec3 w=uAt+uAx*q.x+uAy*q.y+uAz*z; vQ=q; vFace=aN.z; vN=uAx*aN.x+uAy*aN.y+uAz*aN.z; vW=w;
      gl_Position=uProj*vec4(w,1.);
    }`,
  fragment: `${LAYER_GLSL}${SHADE}${ROOM}
    in vec3 vN,vW; in vec2 vQ; in float vFace; out vec4 o;
    uniform vec3 uEye; uniform vec2 uHalf,uHome; uniform float uR,uAir,uOrder; uniform bool uWindow; uniform sampler2D uItem;
    vec3 look(vec2 q, float bias){ return uWindow?layerAt(uHome+q,bias):texture(uItem,q/uHalf*.5+.5,bias).rgb; }
    void main(){
      float d=rrect(vQ,uHalf,uR), a=uR>0.?smoothstep(.75,-.75,d/max(fwidth(d),.001)):1.; vec3 n=normalize(vN), v=normalize(uEye-vW), c;
      if(vFace>.5) c=toLin(look(vQ,0.));
      else if(vFace<-.5){
        // The back: a frame of wood with cloth over it.
        vec3 t=toLin(uWindow?textureLod(uDesk,(uHome+vQ)/uRes,3.5).rgb:textureLod(uItem,vQ/uHalf*.5+.5,3.5).rgb);
        c=mix(vec3(.115,.085,.065),vec3(.20,.15,.11),fbm(vQ*vec2(.02,.4)))+t*.05;
        c=mix(vec3(.33,.25,.17)*(.8+.4*fbm(vQ.yx*vec2(.03,.5))),c*(.55+.45*smoothstep(-15.,-40.,d)),smoothstep(-15.,-17.,d));
      }else{ a=1.; c=uWindow?toLin(textureLod(uDesk,(uHome+vQ*(1.-6./uHalf))/uRes,3.).rgb)*.72:vec3(.72,.70,.66); }
      if(a<.01) discard;
      float lit=max(dot(n,LD),0.)/LD.z, s=shade(vW,uOrder); c*=mix(1.,.34+.66*lit,uAir);
      vec3 r=reflect(-v,n); c+=uAir*(room(r)*.26*s*s+pow(1.-max(dot(n,v),0.),5.)*.22*vec3(1.,.84,.76));
      if(vFace>.5&&!uWindow) c+=uAir*smoothstep(-2.2,-.6,d)*max(0.,dot(normalize(vQ/uHalf),vec2(-.5,-.8)))*.35;
      o=vec4(dim(toSrgb(c),s)*a,a);
    }`,
};

/** Nothing but its depth, which is in front of everything. */
export const MASK = {
  vertex: `uniform vec4 uRect; void main(){ vec2 c=(uRect.xy+(vec2(gl_VertexID&1,gl_VertexID>>1)*2.-1.)*uRect.zw)/uRes*2.-1.; gl_Position=vec4(c.x,-c.y,-1.,1.); }`,
  fragment: `out vec4 o; void main(){ o=vec4(0); }`,
};

/** The shadow of a board that lies on something, on the plane of that. */
export const UNDER = {
  vertex: `out vec2 vP; uniform vec3 uAt,uAx,uAy; uniform vec2 uHalf; uniform mat4 uProj;
    void main(){ vP=(vec2(gl_VertexID&1,gl_VertexID>>1)*2.-1.)*(uHalf+20.); gl_Position=uProj*vec4(uAt+uAx*vP.x+uAy*vP.y,1.); }`,
  fragment: `${REST_GLSL} in vec2 vP; out vec4 o; uniform vec2 uHalf; uniform float uK; void main(){ o=vec4(TINT,1.)*restShade(vP,uHalf)*uK; }`,
};
