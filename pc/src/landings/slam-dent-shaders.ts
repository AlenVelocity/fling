// What a slam does to the live desktop, which cannot be moved: it is dented and
// cracked with light and shade alone. Everything here has a light side and a dark
// one, so it shows on a white window as well as on a black one.

import { LIGHT_GLSL } from "./landing";

/** Bits of the table that fly up, and clouds of dust, for a hard hit. */
export const CHIPS = 90;
export const PUFFS = 30;

const RELIEF = `${LIGHT_GLSL}
const vec3 DARK=vec3(.055,.040,.075), PALE=vec3(1.,.985,.95);
vec4 lay(vec4 under, vec4 on){ return under*(1.-on.a)+on; }
// How a surface that leans this way differs from one that lies flat.
vec4 relief(vec2 slope){
  float m=dot(normalize(vec3(-slope,1.)),LD)/LD.z;
  return m<1.?vec4(DARK,1.)*min((1.-m)*.80,.72):vec4(PALE,1.)*min((m-1.)*.95,.62);
}
// How far the dent is pressed in, seconds after the hit: at once and a little too
// far, and back out from the edge to the middle.
float pressed(float q, float back){ return q<=0.?0.:(1.-exp(-q/.022))*(1.+.30*exp(-q/.07)*cos(q*46.))*(1.-smoothstep(back-.30,back,q)); }
`;

/** The soft part: the ground gives way around the thing, and a ring runs out. */
export const PRESS = {
  vertex: `out vec2 vP; uniform vec4 uThing; uniform float uWide;
    void main(){ vec2 q=vec2(gl_VertexID&1,gl_VertexID>>1)*2.-1.; vP=q*(uThing.zw+uWide); vec2 c=(uThing.xy+vP)/uRes*2.-1.; gl_Position=vec4(c.x,-c.y,0.,1.); }`,
  fragment: `${RELIEF} in vec2 vP; out vec4 o; uniform vec4 uThing; uniform float uQ,uForce,uWide,uBack;
    void main(){
      vec2 h=uThing.zw; float d=rrect(vP,h,4.), e=max(d,0.); vec2 q=abs(vP)-h, dir=sign(vP)*(max(q.x,q.y)>0.?normalize(max(q,0.)+1e-4):q.x>q.y?vec2(1,0):vec2(0,1));
      float in_=pressed(uQ,uBack), reach=20.+44.*uForce, slope=in_*(.30+.55*uForce)*exp(-e/reach)*exp(min(d,0.)/3.);
      // The ring: up, and down again behind it.
      float r=length(vP), run=uQ*2600.*(1.-.55*uQ), x=(r-run)/(20.+run*.045), ring=uForce*exp(-uQ*5.4)*smoothstep(0.,.03,uQ)*exp(-x*x);
      vec2 s=dir*slope+vP/max(r,1.)*(-x*ring*1.7);
      vec4 c=relief(s);
      // The thing stands in it and keeps the light out. Where it stood, the bed is
      // flat, and the rim throws its shadow on that.
      float rim=smoothstep(-7.,5.,rrect(vP+normalize(LD.xy)*(5.+8.*uForce),h,4.)), deep=in_*(.34+.30*uForce)*(d>0.?exp(-e/(5.+9.*uForce)):mix(.24+.5*rim,1.,exp(d/4.))); c=lay(vec4(DARK,1.)*deep,c*(1.-deep*.6));
      o=c*smoothstep(uWide,uWide*.8,max(q.x,q.y));
    }`,
};

/** The plates it breaks into, each tipped toward the middle. */
export const PLATE = {
  vertex: `${RELIEF} layout(location=0) in vec4 aPlate; layout(location=1) in vec3 aTimes; uniform float uQ; flat out vec2 vSlope; flat out float vK; out vec2 vPx;
    void main(){ float k=pressed(uQ-aTimes.x,aTimes.y); vK=k*aTimes.z; vSlope=aPlate.zw*k; vPx=aPlate.xy; vec2 c=aPlate.xy/uRes*2.-1.; gl_Position=k<=.001?vec4(2,2,2,1):vec4(c.x,-c.y,0.,1.); }`,
  fragment: `${RELIEF} flat in vec2 vSlope; flat in float vK; in vec2 vPx; out vec4 o;
    void main(){ float grain=vnoise(vPx*.9)+vnoise(vPx*.31)-1.; o=lay(vec4(DARK,1.)*vK*.10,relief(vSlope*(1.+.25*grain))); }`,
};

/** The cracks. Every point belongs to the crack that is nearest: a first pass over
 *  all of them finds out which, with the distance as its depth. */
export const CRACK = {
  vertex: `layout(location=0) in vec4 aLine; layout(location=1) in vec4 aTimes; layout(location=2) in vec3 aCorner; out vec2 vP; flat out vec4 vLine,vTimes; flat out vec2 vWide;
    void main(){ vec2 a=aLine.xy,b=aLine.zw,d=normalize(b-a+1e-5)*15.,n=vec2(-d.y,d.x); vP=(mod(aCorner.x,2.)<.5?a-d:b+d)+(aCorner.x<1.5?-n:n);
      vLine=aLine; vTimes=aTimes; vWide=aCorner.yz; vec2 c=vP/uRes*2.-1.; gl_Position=vec4(c.x,-c.y,0.,1.); }`,
  fragment: `${RELIEF} in vec2 vP; flat in vec4 vLine,vTimes; flat in vec2 vWide; out vec4 o; uniform float uQ;
    void main(){
      vec2 e=vLine.zw-vLine.xy, w=vP-vLine.xy; float k=clamp(dot(w,e)/dot(e,e),0.,1.); vec2 v=e*k-w; float d=length(v); if(d>15.) discard; gl_FragDepth=.2+d/20.;
      float open=smoothstep(0.,.018,uQ-mix(vTimes.x,vTimes.y,k))*(1.-smoothstep(0.,.24,uQ-mix(vTimes.z,vTimes.w,k))), n=vnoise(vP*.16)*.7+vnoise(vP*.55)*.6, wide=mix(vWide.x,vWide.y,k)*open*(.45+.85*n);
      if(wide<=.02) { o=vec4(0); return; }
      vec2 dir=v/max(d,.02); float side=dot(dir,LD.xy)/.75, lip=1.+.5*wide;
      vec4 c=vec4(DARK,1.)*smoothstep(wide*1.6+5.,wide,d)*(.08+.34*max(-side,0.))*min(wide*.8,1.);
      c=lay(c,vec4(PALE,1.)*smoothstep(wide*.75,wide*1.15,d)*smoothstep(wide*1.15+lip+.9,wide*1.15+lip*.3,d)*(.24+.70*max(side,0.))*min(wide,1.));
      o=lay(c,vec4(DARK*.6,1.)*smoothstep(wide+.35,wide*.5,d)*.90*min(wide*1.3,1.));
    }`,
};

/** Where bit number `gl_InstanceID` leaves from: somewhere along the edge of the
 *  thing, away from it. */
const START = `uniform vec4 uThing; uniform float uQ,uForce,uSeed;
void start(float i, float spread, out vec2 at, out vec2 out_, out vec4 rnd){
  rnd=vec4(hash2(vec2(i*1.37+3.,uSeed)),hash2(vec2(i*2.11+9.,uSeed+5.))); vec2 h=uThing.zw; float a=rnd.x*2.*(h.x+h.y)*2.; vec2 p;
  if(a<2.*h.x) p=vec2(a-h.x,-h.y); else if((a-=2.*h.x)<2.*h.x) p=vec2(a-h.x,h.y); else if((a-=2.*h.x)<2.*h.y) p=vec2(-h.x,a-h.y); else p=vec2(h.x,a-2.*h.y-h.y);
  at=uThing.xy+p; out_=normalize(p/h+(rnd.yz-.5)*spread);
}`;

/** Chips: flat bits of stone that hop up, tumble, and lie down as they fade. */
export const CHIP = {
  vertex: `${LIGHT_GLSL}${START} uniform mat4 uProj; uniform bool uShadow; flat out vec4 vC; out vec2 vL;
    void main(){
      float i=float(gl_InstanceID); vec2 at,out_; vec4 r; start(i,1.1,at,out_,r); float big=r.w*r.w*r.w, size=mix(2.,8.5,big)*(.7+.5*uForce), q=uQ-.012*r.y;
      float v=mix(420.,1500.,r.z*r.z)*(.35+.75*uForce)*mix(1.1,.75,big), g=4300., lasts=2.*v/g, u=q, z=v*u-g*u*u*.5, done=q>lasts?1.:0.;
      if(done>.5){ u=q-lasts; float w=v*.28; z=max(0.,w*u-g*u*u*.5); }
      float gone=smoothstep(.62,.98,q+.12*r.x), far=mix(90.,420.,r.y)*(.4+.75*uForce)*(1.-exp(-q*3.2)); vec3 p=vec3(at+out_*far,z);
      float a=(r.x*6.+q*mix(9.,24.,r.y)*(1.-big*.4))*(q<lasts?1.:.0)+(q>=lasts?r.x*6.+lasts*mix(9.,24.,r.y)*(1.-big*.4):0.), flat_=smoothstep(lasts,lasts+.05,q);
      vec3 ax=normalize(vec3(r.yz-.5,.35)), X=vec3(cos(a),sin(a),0.), Y=vec3(-sin(a),cos(a),0.); float tip=(1.-flat_)*(a*1.3); X=vec3(X.xy*cos(tip),sin(tip));
      vec2 c=vec2[4](vec2(-1.,-.7),vec2(.8,-1.),vec2(-.6,.9),vec2(1.,.5))[gl_VertexID]; vL=c; size*=1.-gone;
      vec3 w=p+(X*c.x+Y*c.y)*size, N=normalize(cross(X,Y)); if(N.z<0.) N=-N; float lit=max(dot(N,LD),0.)/LD.z;
      vC=vec4(mix(vec3(.30,.27,.27),vec3(.93,.90,.84),clamp(lit*.62,0.,1.)),1.)*(q<=0.||uQ<=0.?0.:1.);
      if(uShadow){ vec2 s=w.xy+SL*w.z*.8+1.; vec2 n=s/uRes*2.-1.; gl_Position=vec4(n.x,-n.y,0.,1.); vC=vec4(.05,.04,.08,1.)*mix(.42,.10,smoothstep(0.,130.,w.z)); }
      else gl_Position=uProj*vec4(w,1.);
      if(q<=0.||size<=.1) gl_Position=vec4(2,2,2,1);
    }`,
  fragment: `flat in vec4 vC; in vec2 vL; out vec4 o; void main(){ o=vC; }`,
};

/** Dust: clouds that roll out low over the desktop and thin out. */
export const PUFF = {
  vertex: `${START} out vec2 vL; flat out vec3 vR;
    void main(){
      float i=float(gl_InstanceID); vec2 at,out_; vec4 r; start(i,.7,at,out_,r); float q=max(uQ-.02*r.w,0.), life=mix(.55,.95,r.y), k=q/life;
      float size=mix(26.,72.,r.z)*(.55+.6*uForce)*(.45+1.5*(1.-exp(-q*4.5))), far=mix(20.,190.,r.w)*(.35+.8*uForce)*(1.-exp(-q*4.2));
      vec2 c=vec2(gl_VertexID&1,gl_VertexID>>1)*2.-1.; vL=c; vR=vec3(r.x*40.,k,mix(.30,.52,r.y)*(.4+.6*uForce)*smoothstep(0.,.08,k)*pow(max(1.-k,0.),1.6));
      vec2 n=(at+out_*far+c*size)/uRes*2.-1.; gl_Position=k>=1.||uQ<=0.?vec4(2,2,2,1):vec4(n.x,-n.y,0.,1.);
    }`,
  fragment: `${LIGHT_GLSL} in vec2 vL; flat in vec3 vR; out vec4 o;
    void main(){ float r=dot(vL,vL); if(r>1.) discard; vec2 p=vL*1.7+vR.x; float n=vnoise(p+vR.y)*.62+vnoise(p*2.3-vR.y*2.)*.38, a=smoothstep(0.,.75,(1.-r)*(.35+1.1*n)-.22-.35*vR.y)*vR.z;
      float lit=dot(vL,LD.xy)*.55+n*.5+.15; o=vec4(mix(vec3(.36,.32,.33),vec3(.88,.84,.78),clamp(lit,0.,1.))*a,a); }`,
};
