// What the glass looks like. The picture of the desktop lies at the back of the
// sheet, so a piece that is tipped, or an edge that is broken, moves it.
//
// Without that picture (`uBare`) it is a clear sheet in front of the live desktop.
// Then only what light does on glass can be seen, and it has to be seen on a white
// window as well as on a black one: so every line is a light one beside a dark one,
// and what is tinted has a tone between the two.

import { THICK } from "./glass-break";
import { LIGHT_GLSL, REST_GLSL } from "./landing";

/** Things that are seen through the glass, at most. */
export const BEHIND = 2;

const BASE = `${LIGHT_GLSL}
const float TH=${THICK.toFixed(1)}; const vec2 SLIDE=SL*.72;
`;

/** The room the glass stands in, what is behind the glass, and the shadows on it. */
const ROOM = `${BASE}
uniform vec3 uEye; uniform sampler2D uDesk,uShards,uThings,uItemA,uItemB;
uniform vec3 uAt[${BEHIND}],uAlong[${BEHIND}],uDown[${BEHIND}],uNormal[${BEHIND}]; uniform vec2 uHalfs[${BEHIND}]; uniform float uThere[${BEHIND}];
// Dim, a little lighter above, and one big soft window up on the left.
vec3 room(vec3 p, vec3 r){
  float up=-r.y*.5+.5; vec3 c=mix(vec3(.035,.03,.065),vec3(.30,.27,.38),smoothstep(.25,1.,up));
  if(r.z>.02){
    vec2 h=rot(.32)*(p.xy+r.xy*(1500.-p.z)/r.z-vec2(-60.,-760.)); vec2 q=smoothstep(vec2(560.,430.),vec2(330.,250.),abs(h));
    c+=vec3(1.,.95,.87)*q.x*q.y*(1.-.55*smoothstep(26.,8.,abs(h.x-40.)))*11.;
  }
  float wide=max(dot(r,normalize(vec3(-.62,-.70,.35))),0.); return c+vec3(.80,.86,1.)*wide*wide*wide*1.5;
}
vec4 oneBehind(vec2 px, int i, sampler2D s){
  if(uThere[i]<=0.) return vec4(0);
  vec3 d=vec3(px,0.)-uEye; float k=dot(uAt[i]-uEye,uNormal[i])/dot(d,uNormal[i]); vec3 w=uEye+d*k, r=w-uAt[i]; vec2 q=vec2(dot(r,uAlong[i]),dot(r,uDown[i]));
  float z=max(-w.z,0.), soft=2.+z*.03, gate=smoothstep(2.,-8.,w.z)*uThere[i], m=smoothstep(soft,-soft,rrect(q,uHalfs[i],1.)+soft*.3)*gate;
  float halo=(1.-smoothstep(-10.,70.+z*.05,rrect(q,uHalfs[i],1.)))*gate; if(halo<=0.) return vec4(0);
  float near=exp(-z/760.); vec3 c=textureLod(s,q/uHalfs[i]*.5+.5,1.2+log2(1.+z*.02)).rgb;
  float a=1.-(1.-(.46+.40*near)*m)*(1.-.34*near*halo); return vec4(c*(.06+.46*near)*m,a);
}
vec4 behind(vec2 px){ vec4 a=oneBehind(px,0,uItemA), b=oneBehind(px,1,uItemB); return a+b*(1.-a.a); }
float shadeOf(sampler2D m, vec2 px, float z){
  vec4 k=1.-smoothstep(vec4(0.,3.,34.,140.),vec4(.6,13.,62.,205.),vec4(z)), s=1.-texture(m,(px+SLIDE*z)/uRes)*k; return s.x*s.y*s.z*s.w;
}
float shade(vec2 px, float z){ return shadeOf(uShards,px,z)*shadeOf(uThings,px,z); }
`;

const FRONT = `
uniform sampler2D uNear,uShape; uniform float uT; uniform bool uBare;
vec3 through(vec3 v, vec3 n){ vec3 t=refract(-v,n,1./1.5); return t/max(-t.z,.2)*TH; }
vec4 bare(vec3 at, vec3 N, float loose, float d, vec2 dir, float open, float strong, float n2);
// The front of the glass, which lay at \`rest\` before it broke.
vec4 front(vec2 rest, vec3 at, mat3 R, float loose, bool sheet){
  vec2 uv0=rest/uRes; vec4 v=texture(uNear,uv0); vec3 more=texture(uShape,uv0).rgb;
  if(sheet&&more.b>.52) return vec4(0);
  // Half way between two cracks the ways to them cancel out.
  float d=length(v.xy); if(d<more.b*18.-1.){ v=texelFetch(uNear,ivec2(uv0*vec2(textureSize(uNear,0))),0); d=length(v.xy); }
  vec2 dir=v.xy/max(d,.02); float open=smoothstep(0.,.020,uT-v.z)*(1.-smoothstep(v.w,v.w+.22,uT))*smoothstep(0.,.5,more.x);
  float n1=0.,n2=0.; if(more.b<.6){ n1=vnoise(rest*.031+3.); n2=vnoise(rest*.13); }
  if(uBare) return bare(at,R*vec3(0,0,1),loose,d,dir,open,more.x*(.55+.9*n1),n2);
  float wide=open*(.7+1.9*n1*n1*more.x+loose*(.9+1.9*n2)), s=smoothstep(wide,wide*.4,d)*open;
  // The crack goes down through the thickness at a slant: its foot lies under one
  // side, and is seen through the glass.
  float foot=open*more.x*max(more.g-.52,0.)*20.*(.6+.8*n1), band=smoothstep(foot,foot*.6,d)*smoothstep(.5,1.6,foot)*(1.-loose*.75);
  vec3 n=normalize(vec3(dir*s*(.95+.35*n2),1.)), Vw=normalize(uEye-at), V0=normalize(uEye-vec3(rest,0.));
  vec2 off=through(Vw*R,n).xy-through(V0,vec3(0,0,1)).xy; off-=dir*band*(2.+4.*n1);
  vec2 uv=(rest+off)/uRes, cap=3./uRes, ux=clamp(dFdx(uv),-cap,cap)*.62*(1.+s*1.2), uy=clamp(dFdy(uv),-cap,cap)*.62*(1.+s*1.2);
  vec3 pic=textureGrad(uDesk,uv,ux,uy).rgb;
  if(s>.02){ vec2 ca=off*s*.015/uRes; pic=vec3(textureGrad(uDesk,uv-ca,ux,uy).r,pic.g,textureGrad(uDesk,uv+ca,ux,uy).b); }
  pic=toLin(pic)*mix(vec3(1.),vec3(.76,.83,.87),loose*smoothstep(0.,90.,at.z));
  vec3 N=R*n; float on=smoothstep(0.,.05,length(N.xy)), lit=clamp(dot(N,LD)/LD.z,.0,1.5);
  vec3 c=pic*mix(vec3(1.),mix(vec3(.34,.44,.50),vec3(1.),smoothstep(0.,1.,lit))*(1.+.35*max(lit-1.,0.)),on);
  float f=.06+.94*pow(1.-clamp(dot(N,Vw),0.,1.),5.); c+=room(at,reflect(-Vw,N))*f*on;
  c+=vec3(1.,.96,.9)*pow(max(dot(N,normalize(LD+Vw)),0.),46.)*s*open*(.5+1.3*loose);
  float lightward=dot(dir,-LD.xy)/.72; vec3 side=pic*(.62+.2*n2)+vec3(.75,.86,.88)*(.03+.42*pow(max(lightward,0.),3.)*(.35+1.1*n2)); c=mix(c,side,band*.55);
  float gap=smoothstep(.85,.15,d)*open*(1.-loose); c=mix(c,pic*.16,gap*.8);
  return vec4(c,max(max(smoothstep(wide+.6,wide*.8,d)*step(.05,open),band),gap));
}

// ----- the clear sheet, premultiplied and ready for the page
vec4 lay(vec4 under, vec4 on){ return under*(1.-on.a)+on; }
/** Light, as a veil that is as thick as it is bright. */
vec4 veil(vec3 light){ vec3 c=toSrgb(clamp(light,0.,1.)); return vec4(c,max(c.r,max(c.g,c.b))); }
/** Only what is bright in the room can be seen in clear glass. */
vec3 gleam(vec3 light){ float l=dot(light,vec3(.33)); return light*(.25+.95*smoothstep(.0,.45,l)); }
// \`d\` pixels from a crack that lies in the direction \`dir\`.
vec4 bare(vec3 at, vec3 N, float loose, float d, vec2 dir, float open, float strong, float n2){
  vec3 Vw=normalize(uEye-at); float tipped=smoothstep(0.,.05,length(N.xy)), lean=smoothstep(.02,.5,length(N.xy));
  // The body of the glass, and the room that is in it as soon as it tips.
  float body=loose*(.12+.16*lean); vec4 c=vec4(vec3(.36,.56,.58)*body,body);
  float f=.05+.95*pow(1.-clamp(dot(N,Vw),0.,1.),5.);
  c=lay(c,veil(gleam(room(at,reflect(-Vw,N))*f)*tipped*loose));
  // The crack: dark where it gapes, bright on the side that is turned to the light.
  float side=dot(dir,LD.xy)/.75, w=open*(.45+.85*strong+loose*(.35+.6*n2));
  float gap=smoothstep(w,w*.35,d)*min(1.,.55+strong), bright=smoothstep(w*.7,w*1.2,d)*smoothstep(w*1.2+1.7+loose,w*1.2+.2,d)*(.42+.58*max(side,0.)), dark=smoothstep(w*2.4+4.5,w,d)*(.10+.34*max(-side,0.));
  c=lay(c,vec4(vec3(.02,.03,.05),1.)*dark*open*(.5+.5*strong));
  c=lay(c,vec4(1.,1.,1.,1.)*bright*open*(.62+.38*strong)*(.8+.2*n2));
  return lay(c,vec4(vec3(.03,.05,.07),1.)*gap*open*.86);
}
`;

/** Where a corner of a piece is. `kind` is its middle, how thick it is (0 where it
 *  is the sheet) and how loose. */
const POSE = `
layout(location=0) in vec4 aPlace; layout(location=1) in vec4 aNormal; uniform sampler2D uPose;
vec3 turn(vec4 q, vec3 v){ return v+2.*cross(q.xyz,cross(q.xyz,v)+q.w*v); }
void pose(out vec3 w, out vec4 q, out vec4 kind){
  ivec2 i=ivec2(int(aPlace.w+.5),0); vec4 at=texelFetch(uPose,i,0); q=texelFetch(uPose,i+ivec2(0,1),0); kind=texelFetch(uPose,i+ivec2(0,2),0);
  vec2 p=aPlace.z<0.?mix(kind.xy,aPlace.xy,kind.z>0.?.80+.2*step(.99,kind.z):1.):aPlace.xy;
  float th=TH*(kind.z>0.?kind.z:1.); vec3 middle=vec3(kind.xy,-th*.5); w=turn(q,vec3(p,aPlace.z*th)-middle)+middle+at.xyz; kind.z=at.w;
}
`;

/** Shadows are kept apart by how high is what throws them, so that each can be as
 *  soft as it is high. */
const HEIGHTS = `in float vH; out vec4 o;
void main(){ float h=vH; o=vec4(smoothstep(.5,5.,h)*(1.-smoothstep(14.,30.,h))*.50,smoothstep(12.,30.,h)*(1.-smoothstep(60.,130.,h))*.50,smoothstep(60.,130.,h)*(1.-smoothstep(200.,330.,h))*.44,smoothstep(200.,330.,h)*.34); }`;

/** For every point of the sheet the nearest crack: strips along the cracks, with
 *  the distance as their depth. */
export const NEAREST = {
  vertex: `layout(location=0) in vec4 aLine; layout(location=1) in vec4 aTimes; layout(location=2) in float aCorner; layout(location=3) in vec4 aSlant; layout(location=4) in vec2 aWide;
    out vec2 vP; flat out vec4 vLine,vTimes,vSlant; flat out vec2 vWide;
    void main(){ vec2 a=aLine.xy,b=aLine.zw,d=normalize(b-a+1e-5)*18.,n=vec2(-d.y,d.x); vP=(mod(aCorner,2.)<.5?a-d:b+d)+(aCorner<1.5?-n:n);
      vLine=aLine; vTimes=aTimes; vSlant=aSlant; vWide=aWide; gl_Position=vec4(vP/uRes*2.-1.,0,1); }`,
  fragment: `in vec2 vP; flat in vec4 vLine,vTimes,vSlant; flat in vec2 vWide; layout(location=0) out vec4 o; layout(location=1) out vec4 o2;
    void main(){ vec2 e=vLine.zw-vLine.xy,w=vP-vLine.xy; float k=clamp(dot(w,e)/dot(e,e),0.,1.); vec2 v=e*k-w; float d=length(v); if(d>18.) discard;
      gl_FragDepth=d/20.; o=vec4(v,mix(vTimes.x,vTimes.y,k),mix(vTimes.z,vTimes.w,k)); o2=vec4(mix(vWide.x,vWide.y,k),.5-dot(mix(vSlant.xy,vSlant.zw,k),v/max(d,.05))/20.,d/18.,1.); }`,
};

/** The whole sheet: the live desktop, with shadows on it and what is behind it. */
export const SHEET = `${ROOM} in vec2 vPx; out vec4 o; void main(){ vec4 b=behind(vPx); float s=shade(vPx,0.); o=vec4(b.rgb*s,1.-(1.-b.a)*s); }`;

/** Only where there is a crack. Everywhere else the live desktop shows. */
export const CRACKS = `${ROOM}${FRONT} in vec2 vPx; out vec4 o;
  void main(){ vec4 c=front(vPx,vec3(vPx,0.),mat3(1.),0.,true); if(c.a<=0.) discard; if(uBare){ o=vec4(c.rgb*shade(vPx,0.),c.a); return; } vec4 b=behind(vPx); o=vec4((toSrgb(c.rgb)*shade(vPx,0.)*(1.-b.a)+b.rgb)*c.a,c.a); }`;

/** What is behind the sheet, where a piece has left its place. */
export const HOLE = {
  vertex: `${BASE}${POSE} out vec2 vPx; flat out float vLoose; void main(){ vec3 w; vec4 q,k; pose(w,q,k); vPx=aPlace.xy; vLoose=k.w; vec2 c=aPlace.xy/uRes*2.-1.; gl_Position=k.w>0.?vec4(c.x,-c.y,-.9999,1.):vec4(2.,2.,2.,1.); }`,
  fragment: `uniform sampler2D uDesk; uniform vec4 uHole; uniform bool uBare; uniform float uDeep; in vec2 vPx; flat in float vLoose; out vec4 o;
    void main(){ vec2 q=(vPx-uHole.xy-vec2(46.,74.))/uHole.zw; float deep=exp(-dot(q,q)*1.6);
      // With the live desktop behind the glass it is only darker in there.
      if(uBare){ float a=uDeep*vLoose*(.34+.5*deep); o=vec4(vec3(.05,.05,.10)*a,a); return; }
      vec3 c=vec3(.0035,.003,.009)+(vec3(.012,.011,.028)+toLin(textureLod(uDesk,(vPx-vec2(40.,60.))/uRes,7.).rgb)*.03)*deep; o=vec4(toSrgb(c),1.); }`,
};

export const PIECE = {
  vertex: `${BASE}${POSE} uniform mat4 uProj; out vec3 vW,vN; out vec4 vRest; flat out vec4 vTurn,vKind;
    void main(){ vec3 w; vec4 q,k; pose(w,q,k); vW=w; vRest=vec4(aPlace.xyz,aNormal.w); vN=aNormal.xyz; vTurn=q; vKind=k; gl_Position=uProj*vec4(w,1.);
      if(k.z<=0.&&aPlace.w>.5&&aNormal.z>.9) gl_Position=vec4(2.,2.,2.,1.); }`,
  fragment: `${ROOM}${FRONT} in vec3 vW,vN; in vec4 vRest; flat in vec4 vTurn,vKind; out vec4 o;
    mat3 matrix(vec4 q){ vec3 a=q.xyz*2.; float xx=q.x*a.x,yy=q.y*a.y,zz=q.z*a.z,xy=q.x*a.y,xz=q.x*a.z,yz=q.y*a.z,wx=q.w*a.x,wy=q.w*a.y,wz=q.w*a.z;
      return mat3(1.-yy-zz,xy+wz,xz-wy,xy-wz,1.-xx-zz,yz+wx,xz+wy,yz-wx,1.-xx-yy); }
    vec4 clear(mat3 R, vec3 Vw){
      // What is turned away from us is seen through the piece, and hardly.
      if(vN.z>.9) return dot(R*vec3(0,0,1),Vw)>0.?front(vRest.xy,vW,R,vKind.w,false)*vKind.z:vec4(0);
      if(vN.z<-.9){
        vec3 N=R*vec3(0,0,-1); if(dot(N,Vw)<=0.) return vec4(0); float e=length(texture(uNear,vRest.xy/uRes).xy), a=.34, f=.09+.91*pow(1.-clamp(dot(N,Vw),0.,1.),5.);
        vec4 c=lay(vec4(vec3(.26,.40,.44)*a,a),veil(room(vW,reflect(-Vw,N))*f*1.4));
        return lay(c,vec4(vec3(.72,.90,.92),1.)*(.55*smoothstep(3.2,.6,e)));
      }
      // Where the sheet ends with the screen it has no broken side.
      vec2 rim=min(vRest.xy,uRes-vRest.xy); if((rim.x<3.&&abs(vN.x)>.97)||(rim.y<3.&&abs(vN.y)>.97)) return vec4(0);
      // The broken side: green, ribbed, and bright along both of its edges.
      float dz=-vRest.z, a=vRest.w; vec2 t=vec2(-vN.y,vN.x);
      float rib=sin(a*.21+dz*dz*5.+vnoise(vec2(a*.05,1.))*9.)*.5+sin(a*.63-dz*7.)*.22;
      vec3 N=R*normalize(vec3(vN.xy+t*rib*.34,vN.z+rib*.12)); float f=.05+.95*pow(1.-clamp(abs(dot(N,Vw)),0.,1.),4.), lit=max(dot(N,LD),0.), low=smoothstep(0.,-50.,vW.z);
      vec3 c=mix(vec3(.13,.33,.34),vec3(.02,.09,.11),dz)*(.45+.9*lit)+vec3(.20,.42,.43)*(.04+.30*lit)*(1.-.5*dz);
      float al=dot(N,Vw)>0.?.80:.30; vec4 o=lay(vec4(toSrgb(c)*al,al),veil(room(vW,reflect(-Vw,N))*f+vec3(1.,.97,.92)*pow(max(dot(N,normalize(LD+Vw)),0.),30.)*.8));
      o=lay(o,vec4(.86,.98,.98,1.)*(smoothstep(.16,.0,dz)+.45*smoothstep(.9,1.,dz))*(.28+.62*lit)*al*1.25); return vec4(o.rgb*mix(1.,.40,low),o.a);
    }
    void main(){
      mat3 R=matrix(vTurn); vec3 Vw=normalize(uEye-vW),c; float al=1.;
      if(abs(vN.z)<=.9){
        // The upper edge of a side is as high as the sheet. It goes when its crack
        // closes, or a hair line would stay for as long as anything is drawn.
        float shut=texture(uNear,vRest.xy/uRes).w; al=1.-smoothstep(shut,shut+.22,uT); if(al<=0.) discard;
      }
      if(uBare){ o=clear(R,Vw)*al; o.rgb*=shade(vW.xy,max(vW.z,0.)); return; }
      if(vN.z>.9){ c=front(vRest.xy,vW,R,vKind.w,false).rgb; al=vKind.z; }
      else if(vN.z<-.9){
        vec3 N=R*vec3(0,0,-1), pic=toLin(textureLod(uDesk,vRest.xy/uRes,1.).rgb); float f=.09+.91*pow(1.-clamp(dot(N,Vw),0.,1.),5.), lit=max(dot(N,LD),0.), e=length(texture(uNear,vRest.xy/uRes).xy);
        c=pic*vec3(.26,.36,.42)*(.45+.8*lit)+vec3(.012,.018,.026)+room(vW,reflect(-Vw,N))*f*1.6; c+=vec3(.42,.66,.68)*(.5*smoothstep(7.,0.,e)+.5*smoothstep(2.2,.4,e))*(.10+.5*lit);
      }else{
        // The broken side: ribbed the way glass breaks. Near the edge it carries its
        // own picture, and further down what lies behind it on the screen, bent.
        float dz=-vRest.z, a=vRest.w; vec2 t=vec2(-vN.y,vN.x);
        float rib=sin(a*.21+dz*dz*5.+vnoise(vec2(a*.05,1.))*9.)*.5+sin(a*.63-dz*7.)*.22;
        vec3 N=R*normalize(vec3(vN.xy+t*rib*.34,vN.z+rib*.12)); float f=.05+.95*pow(1.-clamp(dot(N,Vw),0.,1.),4.);
        vec3 own=toLin(textureLod(uDesk,(vRest.xy-vN.xy*(4.+12.*dz)+t*rib*8.)/uRes,2.).rgb);
        vec2 px=uEye.xy+(vW.xy-uEye.xy)*uEye.z/(uEye.z-vW.z); vec3 beyond=toLin(textureLod(uDesk,(px-N.xy*34.+t*rib*10.)/uRes,1.6).rgb);
        float air=smoothstep(-6.,30.,vW.z), lit=max(dot(N,LD),0.);
        c=mix(own*mix(vec3(.50,.70,.72),vec3(.08,.17,.20),dz)*(.35+.8*lit),(own*(1.-dz)*.45+beyond*.62)*vec3(.62,.90,.90)*(.62+.6*lit),air);
        c+=vec3(.34,.60,.62)*(.02+.16*lit)*(1.-.5*dz)+room(vW,reflect(-Vw,N))*f+vec3(1.,.97,.92)*pow(max(dot(N,normalize(LD+Vw)),0.),30.)*.8;
        c+=vec3(.75,.95,.95)*(smoothstep(.13,.0,dz)+.5*smoothstep(.9,1.,dz))*(.05+.55*lit); c*=mix(1.,.40,smoothstep(0.,-50.,vW.z));
      }
      vec4 b=vW.z<46.?behind(vW.xy)*(1.-smoothstep(4.,46.,vW.z)):vec4(0.); c=toSrgb(c)*shade(vW.xy,max(vW.z,0.)); if(vN.z>.9) c=c*(1.-b.a)+b.rgb; o=vec4(c*al,al);
    }`,
};

export const PIECE_SHADOW = {
  vertex: `${BASE}${POSE} out float vH; void main(){ vec3 w; vec4 q,k; pose(w,q,k); vH=w.z; vec2 p=w.xy+SLIDE*max(w.z,0.); gl_Position=k.w>0.?vec4(p/uRes*2.-1.,0,1):vec4(2.,2.,2.,1.); }`,
  fragment: HEIGHTS,
};

export const BLUR = `in vec2 vUv; out vec4 o; uniform sampler2D uS; uniform vec2 uD;
  void main(){ vec4 s=texture(uS,vUv),w=vec4(1); const vec4 k=-.5/(vec4(1.25,3.4,8.,14.)*vec4(1.25,3.4,8.,14.));
    for(int i=0;i<14;i++){ float x=float(i)*2.+1.5; vec4 e=2.*exp(k*x*x); s+=(texture(uS,vUv+uD*x)+texture(uS,vUv-uD*x))*e; w+=2.*e; } o=s/w; }`;

/** The thing is a thin board: `aSide` is 0 on its face and 1 at the back of its
 *  four sides. */
const BOARD = `${BASE} in vec3 aCorner; uniform vec3 uC,uU,uD,uN; uniform vec2 uHalf; vec3 place(out vec2 uv){ vec2 p=aCorner.xy*uHalf; uv=aCorner.xy*.5+.5; return uC+uU*p.x+uD*p.y-uN*aCorner.z*4.; }`;

export const THING = {
  vertex: `${BOARD} uniform mat4 uProj; uniform bool uStamp; out vec2 vUv,vOut; out vec3 vW;
    void main(){ vec3 w=place(vUv); vW=w; vOut=aCorner.xy; gl_Position=uProj*vec4(w,1.);
      // As if it lay flat on the glass: what comes through later comes out of it.
      if(uStamp) { vec4 f=uProj*vec4(0,0,-.25,1.); gl_Position.z=f.z/f.w*gl_Position.w; } }`,
  fragment: `${ROOM} in vec2 vUv,vOut; in vec3 vW; out vec4 o; uniform vec3 uU,uD,uN; uniform sampler2D uItem; uniform bool uSide; uniform float uUnder;
    void main(){
      float dark=mix(uSide?.16:.10,1.,smoothstep(-230.,-1.,vW.z)), sh=shadeOf(uShards,vW.xy,max(vW.z,0.))*mix(1.,shadeOf(uThings,vW.xy,max(vW.z,0.)+3.),uUnder);
      if(uSide){ vec2 e=abs(vOut.x)>abs(vOut.y)?vec2(sign(vOut.x),0.):vec2(0.,sign(vOut.y)); vec3 n=uU*e.x+uD*e.y;
        o=vec4(toSrgb((toLin(textureLod(uItem,clamp(vUv,.01,.99),3.).rgb)*(.35+.9*max(dot(n,LD),0.))+.03)*dark)*sh,1.); return; }
      vec3 Vw=normalize(uEye-vW), c=toLin(textureGrad(uItem,vUv,dFdx(vUv)*.8,dFdy(vUv)*.8).rgb); float on=smoothstep(0.,.08,length(uN.xy));
      c*=mix(1.,.62+.38*clamp(dot(uN,LD)/LD.z,0.,1.4),on); c+=room(vW,reflect(-Vw,uN))*(.04+.96*pow(1.-clamp(dot(uN,Vw),0.,1.),5.))*on*.8;
      o=vec4(toSrgb(c*dark)*sh,1.);
    }`,
};

export const THING_SHADOW = {
  vertex: `${BOARD} out float vH; void main(){ vec2 uv; vec3 w=place(uv); vH=w.z; vec2 p=w.xy+SLIDE*max(w.z,0.); gl_Position=vec4(p/uRes*2.-1.,0,1); }`,
  fragment: HEIGHTS,
};

/** The shadow of a thing that has all but come to rest. */
export const RESTING = {
  vertex: `out vec2 vP; uniform vec4 uRect; uniform mat4 uProj; void main(){ vec2 q=vec2(gl_VertexID&1,gl_VertexID>>1)-.5; vP=q*(uRect.zw+40.); gl_Position=uProj*vec4(uRect.xy+vP,.2,1.); }`,
  fragment: `${REST_GLSL} in vec2 vP; out vec4 o; uniform vec4 uRect; uniform float uK; void main(){ o=vec4(TINT,1.)*restShade(vP,uRect.zw*.5)*uK; }`,
};
