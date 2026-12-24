// The desktop as a skin of liquid: how it moves, and what it looks like.
//
// `uBare`: there is no still of the desktop. What water does to light is laid over
// the live one instead: shade in the troughs, light that gathers under the crests,
// and what the water mirrors. Each has a tone of its own, so that the waves show on
// a white window as well as on a black one.

import { LIGHT_GLSL, REST_GLSL } from "./landing";

/** At most this many push the skin up at a time. */
export const PUSHES = 8;
/** Drops that fall into it at the same moment. */
export const DROPS = 6;
/** How far beyond its own edges a thing lifts the skin. */
export const AROUND = 116;

/** How high the skin stands over something that pushes from below. `b` is its
 *  middle, its angle, and how far it pushes. */
const BUMP = `
float bump(vec2 px, vec4 b, vec2 half_){
  vec2 q=rot(-b.z)*(px-b.xy), e=(abs(q)-half_+8.)/34.; if(b.w==0.||max(e.x,e.y)>9.) return 0.;
  vec2 w=1./(1.+exp(clamp(e*2.1,-20.,20.))); float inside=1.-clamp(dot(q/half_,q/half_)*.5,0.,1.); return b.w*w.x*w.y*(.84+.30*inside);
}`;

/** Height in red, speed in green. Waves run out from everything that moves. */
export const WAVES = `${BUMP}
in vec2 vUv; out vec4 o; uniform sampler2D uS; uniform vec2 uN; uniform float uDt,uCell,uDamp; uniform int uCount;
uniform vec4 uNow[${PUSHES}],uWas[${PUSHES}]; uniform vec2 uHalfs[${PUSHES}]; uniform vec4 uDrop[${DROPS}];
void main(){
  vec2 e=1./uN; vec4 s=texture(uS,vUv);
  vec2 sum=texture(uS,vUv-vec2(e.x,0)).rg+texture(uS,vUv+vec2(e.x,0)).rg+texture(uS,vUv-vec2(0,e.y)).rg+texture(uS,vUv+vec2(0,e.y)).rg-4.*s.rg;
  vec2 px=vUv*uN*uCell; float c=560./uCell, v=s.g+c*c*sum.r*uDt+sum.g*.035, h=s.r;
  v*=1.-uDamp*uDt; v-=h*2.2*uDt;
  // What a thing pushes aside.
  for(int i=0;i<uCount;i++) h-=(bump(px,uNow[i],uHalfs[i])-bump(px,uWas[i],uHalfs[i]))*.62;
  for(int i=0;i<${DROPS};i++){ vec4 k=uDrop[i]; if(k.w!=0.){ vec2 q=(px-k.xy)/k.z; h+=k.w*exp(-dot(q,q))*(1.-dot(q,q)*.9); } }
  h+=v*uDt;
  // The edges of the screen swallow what reaches them.
  vec2 rim=min(px,uN*uCell-px); float edge=smoothstep(0.,70.,min(rim.x,rim.y)); h*=mix(.985,1.,edge); v*=mix(.97,1.,edge);
  o=vec4(clamp(h,-90.,90.),clamp(v,-4000.,4000.),0,1);
}`;

const SKIN = `${LIGHT_GLSL}
in vec2 vUv; in vec2 vPx; out vec4 o;
uniform sampler2D uS,uDesk; uniform vec2 uN; uniform float uCell,uCalm; uniform bool uBare;
float waves(vec2 px){ vec2 u=px/(uN*uCell),e=.5/uN; return uCalm*.25*(texture(uS,u+e).r+texture(uS,u+e*vec2(-1,1)).r+texture(uS,u+e*vec2(1,-1)).r+texture(uS,u-e).r); }
vec3 env(vec3 r){ return mix(vec3(.10,.08,.24),vec3(1.,.82,.74),smoothstep(.30,1.,-r.y*.5+.5)); }
// A big soft window up and to the left. It is what makes wet things look wet.
float box(vec3 r){
  vec3 X=normalize(cross(vec3(0,-1,0),LD)),Y=cross(LD,X); float z=dot(r,LD); if(z<=0.) return 0.;
  vec2 p=rot(.25)*(vec2(dot(r,X),dot(r,Y))/z), a=smoothstep(vec2(.36,.20),vec2(.20,.09),abs(p)); return a.x*a.y*(1.-.55*smoothstep(.035,.0,abs(p.x)));
}
// How far the slope moves what is seen.
vec2 bend(vec2 slope){ return -slope/(1.+length(slope)*.55)*46.; }
float crowding(vec2 px){ return waves(px+4.)+waves(px-4.)-2.*waves(px); }
vec3 dull(vec3 c, vec3 n, float steep, float lap){ float lit=dot(n,normalize(vec3(-.42,-.62,.66)))/.66; return c*mix(1.,clamp(lit,.12,1.75),smoothstep(0.,.06,steep))*clamp(1.-lap*.09,.72,1.6); }
vec3 shine(vec3 c, vec3 n, float steep){
  vec3 r=reflect(vec3(0,0,-1),n); float f=.03+.97*pow(1.-n.z,3.2), s=box(r)*.62+pow(max(dot(n,normalize(LD+vec3(0,0,1))),0.),40.)*.07, on=smoothstep(.015,.10,steep);
  return mix(c,env(r),clamp(f,0.,.75)*on)+s*on*vec3(1.,.95,.88);
}
const vec3 DEEP=vec3(.02,.12,.23);
vec4 lay(vec4 under, vec4 on){ return under*(1.-on.a)+on; }
// All of that without a desktop, to be laid over the live one.
vec4 film(vec3 n, float steep, float lap){
  float lit=dot(n,normalize(vec3(-.42,-.62,.66)))/.66, side=(clamp(lit,.1,1.9)-1.)*smoothstep(0.,.10,steep), gather=clamp(-lap*.10,-.42,.80);
  vec4 c=vec4(DEEP,1.)*clamp(max(-side,0.)*.62+max(-gather,0.)*.75,0.,.66);
  c=lay(c,vec4(.80,.93,1.,1.)*clamp(max(side,0.)*.50+gather*max(gather,0.)*1.1+max(gather,0.)*.25,0.,.72));
  vec3 r=reflect(vec3(0,0,-1),n); float f=.03+.97*pow(1.-n.z,3.2), s=box(r)*.85+pow(max(dot(n,normalize(LD+vec3(0,0,1))),0.),40.)*.10, on=smoothstep(.015,.10,steep);
  c=lay(c,vec4(toSrgb(env(r)),1.)*clamp(f,0.,.75)*on); return lay(c,vec4(1.,.985,.95,1.)*clamp(sqrt(s)*on*.88,0.,.9));
}
`;

/** The light that waves throw on what is under them: a net with round meshes that
 *  drift and change. */
const NET = `float net(vec2 p, vec2 slope){
  float t=mod(uTime,600.); p=(p-slope*90.)/78.; p+=(vec2(vnoise(p*.9+t*.5),vnoise(p*.9+17.-t*.4))-.5)*1.5; vec2 c=floor(p), f=p-c; float one=9., two=9.;
  for(int i=0;i<9;i++){ vec2 g=vec2(i%3-1,i/3-1), r=hash2(c+g), d=g+.5+.40*sin(t*(1.2+r.yx*1.3)+r*6.283)-f; float l=dot(d,d); if(l<one){ two=one; one=l; } else two=min(two,l); }
  float edge=sqrt(two)-sqrt(one), wide=.35+.9*vnoise(p*.7-t*.3); return exp(-edge*edge*60./wide)*.62+exp(-edge*7./wide)*.38;
}`;

/** The skin wherever there is nothing but waves. Where it is calm the live screen
 *  shows. */
export const CALM = `${SKIN}${NET}
void main(){
  const float e=1.5; vec2 slope=vec2(waves(vPx+vec2(e,0))-waves(vPx-vec2(e,0)),waves(vPx+vec2(0,e))-waves(vPx-vec2(0,e)))/(2.*e);
  slope*=smoothstep(.004,.012,length(slope)); float steep=length(slope), lap=crowding(vPx); lap*=smoothstep(.04,.12,abs(lap));
  vec2 off=bend(slope), at=vUv+off/uRes, ux=dFdx(at), uy=dFdy(at);
  if(steep==0.&&lap==0.){ o=vec4(0); return; }
  if(uBare){
    float stir=smoothstep(.01,.20,steep+abs(lap)*.05), light=stir>.02?net(vPx,slope):0.;
    o=film(normalize(vec3(-slope*1.9,1.)),steep*1.9,lap*1.4); o=lay(o,vec4(DEEP,1.)*stir*.16*(1.-light)); o=lay(o,vec4(.86,.96,1.,1.)*stir*light*.46); return;
  }
  float ca=.10*min(steep,1.); vec3 n=normalize(vec3(-slope,1.));
  vec3 c=vec3(textureGrad(uDesk,at-off*ca/uRes,ux,uy).r,textureGrad(uDesk,at,ux,uy).g,textureGrad(uDesk,at+off*ca/uRes,ux,uy).b);
  o=vec4(toSrgb(shine(dull(toLin(c),n,steep,lap),n,steep)),1.);
}`;

/** The skin around one thing: domed over it, torn open, running off it, and the
 *  thing itself where it has. */
export const OVER = `${SKIN}${BUMP}${REST_GLSL}
uniform sampler2D uItem,uUnder; uniform bool uSeen,uStacked;
uniform vec4 uB; uniform vec2 uHalf; uniform float uOpen,uSeed,uWet,uLift,uClear,uMen,uEdge;
vec2 qOf(vec2 px){ return rot(-uB.z)*(px-uB.xy); }
// How far inside the hole, in pixels.
float hole(vec2 q){ float n=(vnoise(q*.0125+uSeed)-.5)*.75+(vnoise(q*.027-uSeed)-.5)*.28; return (uOpen*1.62-.22-length(q/uHalf)*.7+n*.55)*min(uHalf.x,uHalf.y); }
float height(vec2 px){
  vec2 q=qOf(px); float d=rrect(q,uHalf,0.), k=hole(q)+13.;
  // The edge of the skin rolls up as it runs off.
  float bead=k>-26.&&k<13.?1.-pow(k/(k>0.?13.:26.),2.):0.; bead=max(bead,0.)*15.*smoothstep(24.,-6.,d)*smoothstep(.0,.16,uOpen);
  return waves(px)+bump(px,uB,uHalf)+bead+exp(-pow((d-2.)/9.,2.))*uMen*smoothstep(0.,14.,k+17.);
}
// What the skin is a picture of: the screen, and all that has come up before.
vec3 below(vec2 uv, vec2 ux, vec2 uy){
  vec3 c=textureGrad(uDesk,uv,ux,uy).rgb; if(!uStacked) return c;
  vec4 u=textureLod(uUnder,vec2(uv.x,1.-uv.y),0.); return c*(1.-u.a)+u.rgb;
}
void main(){
  vec2 px=vPx, q=qOf(px); float d=rrect(q,uHalf,0.), ho=hole(q), wide=length(fwidth(px))*.7071;
  float soft=boxShadow(q-rot(-uB.z)*vec2(10.,22.)*uLift,uHalf-4.*uLift,2.+24.*uLift)*smoothstep(.3,1.,uOpen)*.5*min(uLift*1.6,1.), contact=restShade(q,uHalf)*uEdge;
  float show=smoothstep(-1.,1.,ho)*clamp(.5-d/wide,0.,1.);

  vec4 skin=vec4(0);
  if(uSeen){
    const float e=1.5; vec2 slope=vec2(height(px+vec2(e,0))-height(px-vec2(e,0)),height(px+vec2(0,e))-height(px-vec2(0,e)))/(2.*e);
    float drawn=smoothstep(.004,.012,length(slope)); slope*=drawn; float steep=length(slope), lap=crowding(px); lap*=smoothstep(.04,.12,abs(lap));
    vec2 off=bend(slope), at=vUv+off/uRes, ux=dFdx(at), uy=dFdy(at); float ca=.10*min(steep,1.); vec3 n=normalize(vec3(-slope,1.));
    float under=smoothstep(10.,-26.,d)*.34*smoothstep(8.,60.,uB.w);
    if(show<1.&&uBare){
      if(under>0.) skin=vec4(texture(uItem,(q+rot(-uB.z)*off*.5)/uHalf*.5+.5,2.5).rgb*.86,1.)*min(under*1.9,1.)*smoothstep(12.,-4.,d);
      skin=lay(skin,film(n,steep,lap));
    } else if(show<1.&&(steep>0.||lap!=0.||under>0.)){
      vec3 c=toLin(vec3(below(at-off*ca/uRes,ux,uy).r,below(at,ux,uy).g,below(at+off*ca/uRes,ux,uy).b));
      // It shows through the skin that is stretched over it.
      if(under>0.) c=mix(c,toLin(textureLod(uItem,(q+rot(-uB.z)*off*.5)/uHalf*.5+.5,2.5).rgb)*.8+.02,under);
      skin=vec4(toSrgb(shine(dull(c,n,steep,lap),n,steep)),1.);
    }
  }
  float dark=sqrt(1.-soft); skin=vec4(skin.rgb*dark,1.-(1.-skin.a)*dark); skin=skin*(1.-contact)+vec4(TINT,1.)*contact;
  if(show<=0.){ o=skin; return; }

  // The thing itself, with drops left standing on it that run down and dry.
  vec2 io=vec2(0); float glow=0., ds=0.;
  if(uWet>0.) for(int i=0;i<11;i++){
    vec2 rnd=hash2(vec2(float(i),uSeed)); float rad=mix(2.5,17.,pow(hash1(rnd+3.),3.2))*uWet; if(rad<1.6) continue;
    vec2 c=(rnd*2.-1.)*(uHalf-16.); c.y+=pow(1.-uWet,2.)*(20.+90.*hash1(rnd+9.));
    vec2 k=(q-c)*vec2(1.,1.-.25*(1.-uWet)); float dd=length(k)/rad;
    if(dd<1.){ float z=sqrt(1.-dd*dd); io=-k*(1.-z)*1.1; glow=pow(max(dot(normalize(vec3(k/rad,z)),normalize(LD+vec3(0,0,1))),0.),60.)*1.3+.10*dd*dd; ds=-dd*.18; }
    else if(dd<1.5&&k.y>0.) ds=min(ds,-.22*(1.5-dd));
  }
  vec3 it=toLin(texture(uItem,(q+io)/uHalf*.5+.5).rgb)*(1.+ds)+glow;
  it+=smoothstep(.5,0.,abs((q.x+q.y*.6)/uHalf.x*.5-.9+uClear*1.9))*.16*(1.-smoothstep(.9,1.,uClear));
  it=mix(it,it*1.25+.05,smoothstep(-2.5,-.3,d)*step(dot(q/uHalf,vec2(.4,.7)),0.)*(1.-uEdge));
  it*=1.-.35*smoothstep(26.,0.,ho)*step(ho,26.)*(1.-smoothstep(.9,1.02,uOpen));
  o=mix(skin,vec4(toSrgb(it),1.),show);
}`;

/** What was drawn aside, onto the page. */
export const SHOW = `in vec2 vUv; out vec4 o; uniform sampler2D uUnder; void main(){ o=texture(uUnder,vec2(vUv.x,1.-vUv.y)); }`;
