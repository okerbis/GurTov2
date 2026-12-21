/*
 * JARVIS Command Center: the "mind" (GPU plasma core, sparks and bloom).
 * Ported unchanged from the approved Command Center design (Main.dc.html); the only addition is the
 * uWarn/uOk grade in the final mix pass, used for the error and success states.
 * Local asset; no network access.
 */
'use strict';
/* The mind: a volumetric plasma sphere computed on the GPU.
   uK = listening, thinking, speaking, executing. uF = firing impulses: a point on the sphere and its age in seconds. */
const VERT = 'attribute vec2 a;void main(){gl_Position=vec4(a,0.,1.);}';
const NOISE = `
precision highp float;
uniform sampler2D uN;
float n3(vec3 x){vec3 i=floor(x),f=fract(x);f=f*f*(3.-2.*f);
  vec2 t=texture2D(uN,(i.xy+vec2(37.,17.)*i.z+f.xy+.5)/256.).yx;return mix(t.x,t.y,f.z);}
`;
const MIND = NOISE + `
uniform vec2 uRes,uC;uniform float uR,uT,uS,uAmp,uFlash;uniform vec4 uK;uniform vec4 uF[6];
mat2 rot(float a){float c=cos(a),s=sin(a);return mat2(c,-s,s,c);}
float ridge(float n){return 1.-abs(2.*n-1.);}
float hash(vec2 p){return fract(sin(dot(p,vec2(127.1,311.7)))*43758.5453);}
// lightning-like web: warped ridged noise, thin bright filaments inside soft smoke
vec3 web(vec3 p,float seed,float sharp){
  float t=uT;
  vec3 q=p*2.5+seed;
  vec3 w=vec3(n3(q+vec3(0.,t*.16,0.)),n3(q+vec3(5.2,1.3,t*.14)),n3(q+vec3(t*.12,9.2,3.7)))-.5;
  vec3 s=p*3.7+w*3.1+seed;
  vec3 w2=vec3(n3(s*2.3+t*.22),n3(s*2.3+7.7-t*.18),n3(s*2.3+13.1))-.5;
  s+=w2*.95;
  float a=ridge(n3(s*1.15+vec3(0.,0.,t*.10)));
  float b=ridge(n3(s*2.9-vec3(t*.13,0.,0.)));
  float c=ridge(n3(s*6.6+vec3(0.,t*.2,0.)));
  float cloud=n3(p*1.9+w*1.7+seed*1.7+t*.05);
  float mask=smoothstep(.34,.70,cloud);
  float fil=pow(a,sharp)*(.55+.75*b)+pow(b,sharp*.8)*a*.62*mask+pow(c,sharp*.62)*b*a*.42*mask;
  float smoke=mask*(.26*a*a+.26*b*a*c)+.025*cloud;
  return vec3(fil*(.16+1.1*mask),smoke,mask);
}
float fire(vec3 n){
  float e=0.;
  for(int i=0;i<6;i++){float d=acos(clamp(dot(n,uF[i].xyz),-1.,1.));float g=uF[i].w;
    float r=g*1.25;e+=exp(-pow((d-r)*5.5,2.))*exp(-g*1.15)+exp(-d*d*22.)*exp(-g*3.2)*1.6;}
  return e;
}
void main(){
  vec2 fc=gl_FragCoord.xy;fc.y=uRes.y-fc.y;
  vec2 p=(fc-uC)/uR;
  float r=length(p);
  if(r>2.6){gl_FragColor=vec4(0.);return;}
  float an=atan(p.y,p.x);
  vec2 dir=p/max(r,1e-4);
  float th=uK.y,ls=uK.x,spk=uK.z;
  float energy=1.+.55*th+.55*uAmp+.25*uK.w;
  // speech ripples and the living, uneven outline
  float edge=1.+.020*(n3(vec3(dir*1.8,uT*.35))-.5)+.030*uAmp*sin(an*11.+uT*8.)*n3(vec3(dir*3.,uT*1.4));
  float ri=r/edge;
  vec3 deep=vec3(.010,.085,.42),blue=vec3(.035,.30,1.),cyan=vec3(.28,.74,1.),white=vec3(.86,.97,1.),uv=vec3(.42,.30,1.);
  vec3 col=vec3(0.);
  float inside=smoothstep(1.004,.985,ri);
  if(ri<1.){
    // concentric shells, front and back, give real parallax as the sphere turns
    for(int i=0;i<3;i++){
      float fi=float(i),R=1.-fi*.20,k=R*R-ri*ri;
      if(k<=0.)continue;
      float z=sqrt(k);
      for(int j=0;j<2;j++){
        float side=j==0?1.:-1.;
        vec3 n=vec3(p/edge,z*side);
        float front=.5+.5*side*z;
        vec3 m=n;m.xz*=rot(uS*(.10+.035*fi)*(i==1?-1.:1.)+fi);m.yz*=rot(.35+.12*sin(uS*.07+fi));
        vec3 f=web(m,fi*11.3+float(j)*0.,15.-fi*2.);
        float e=fire(normalize(n));
        float limb=i==0?min(1.7,.52/(z/R+.26)):.62*smoothstep(0.,.42,z/R);          // surfaces glow where we look along them
        float lum=(j==0?1.:.42)*(i==0?1.:.62-.10*fi);
        float fl=f.x*lum*limb*(.88+1.7*e*(1.+.5*th))*energy;
        fl=fl/(1.+.42*fl);
        float sm=f.y*lum*limb*(.55+.40*e)*energy;
        col+=mix(blue,cyan,clamp(fl*1.1,0.,1.))*fl*1.15+white*pow(fl,2.6)*.85;
        col+=mix(deep,blue,f.y*1.6)*sm*.85;
        col+=uv*fl*(.10+.55*th*f.z)*(1.-front*.4);
      }
    }
    // hollow the middle a little so the nucleus reads
    col*=mix(.34,1.,smoothstep(.20,.62,ri));
    col+=deep*.06*(1.-ri*ri);
  }
  // limb: several fine strands wound round the sphere
  float lit=.55+.75*n3(vec3(dir*1.3,uT*.10+3.))+.9*pow(n3(vec3(dir*2.6,uT*.22+9.)),3.);
  for(int i=0;i<4;i++){
    float fi=float(i);
    float off=1.-.012*fi+.026*(n3(vec3(dir*(1.5+fi*.6),uT*.16+fi*7.))-.5)*(1.+fi*.5);
    float d=abs(ri-off);
    col+=(fi<1.?cyan:blue)*lit*(.0034/(d+.0034))*(.60-.10*fi)*energy*smoothstep(.16,.0,d);
  }
  col+=blue*exp(-abs(ri-1.)*17.)*.12*lit*energy;
  // knots of light travelling along the limb
  for(int i=0;i<4;i++){
    float fi=float(i),a=fi*1.71+uS*(.07+.02*fi)*(mod(fi,2.)<.5?1.:-1.)+.5*sin(uT*.13+fi);
    vec2 h=vec2(cos(a),sin(a));vec2 dd=p-h;float ta=dot(dd,vec2(-h.y,h.x)),no=dot(dd,h)+ta*ta*.5;
    float fk=.55+.45*n3(vec3(fi*9.,uT*1.6,2.));
    col+=(cyan*exp(-(ta*ta*20.+no*no*620.))+white*exp(-(ta*ta*90.+no*no*900.))*.95+blue*exp(-dot(dd,dd)*34.)*.30)*fk*energy;
  }
  // flames licking off the surface
  if(ri>.93&&r<1.75){
    float o=max(r-1.,0.);
    vec3 fp=vec3(dir*(2.5+o*.7),o*3.4-uT*.24);
    vec3 fw=vec3(n3(fp*1.6),n3(fp*1.6+5.),n3(fp*1.6+11.))-.5;
    float f1=ridge(n3(fp*1.5+fw*1.7)),f2=ridge(n3(fp*3.4+fw*2.2+3.));
    float reach=pow(n3(vec3(dir*1.7,uT*.12+20.)),2.)*(1.15+.6*uAmp+.5*th);
    float fall=exp(-o/(.045+.20*reach))*smoothstep(.93,1.01,ri);
    float fx=pow(f1,11.)*(.3+f2)+pow(f2,12.)*.45;
    col+=(mix(blue,cyan,fx)*fx*1.0+blue*f1*f2*.16)*vec3(.7,.72,1.15)*fall*energy;
  }
  col+=blue*.035*exp(-max(r-1.,0.)*3.2)*(1.+.5*uAmp);
  // three great orbital streams, passing behind and in front
  for(int i=0;i<3;i++){
    float fi=float(i);
    vec2 q=rot(.10-.21*fi+.05*sin(uS*.09+fi))*p;
    float A=1.50+.17*fi,B=.30+.13*fi+.04*sin(uS*.11+fi*2.);
    q.y+=(fi-1.)*-.12;
    float L=length(q/vec2(A,B)),d=abs(L-1.)*L/max(length(q/vec2(A*A,B*B)),1e-3);
    float fr=smoothstep(-.25,.35,q.y/B);
    float occ=mix(inside*.86,0.,fr);
    float oa=atan(q.y/B,q.x/A);
    float run=.35+.65*pow(.5+.5*sin(oa*2.-uS*(.55+.1*fi)+fi*2.),3.);
    col+=(blue*(.010/(d+.010))*.55+cyan*(.0030/(d+.0030))*.8*run)*(1.-occ)*(.35+.65*fr)*smoothstep(2.2,1.2,r);
  }
  // nucleus: engraved rings around a white-hot point
  float cr=r/(1.+.10*uAmp);
  if(cr<.42){
    float gl=smoothstep(.36,.10,cr);
    for(int i=0;i<7;i++){
      float fi=float(i),rr=.095+.034*fi,d=abs(cr-rr);
      float sg=an*(5.+fi*3.)/6.28318+uS*(.10+.05*fi)*(mod(fi,2.)<.5?1.:-1.);
      float on=step(.36,hash(vec2(floor(sg*3.),fi)));
      float w=.0024+.0012*step(4.5,fi)*0.;
      col+=mix(cyan,blue,fi/7.)*(w/(d+w))*(.30+.85*on)*(1.05-fi*.10)*smoothstep(.05,.0,d);
    }
    float tick=step(.5,fract(an*36./6.28318+uS*.12))*smoothstep(.007,.002,abs(cr-.262));
    col+=cyan*tick*.55+blue*gl*.10;
  }
  float br=.92+.08*sin(uT*1.3)+.85*uAmp+.20*th;
  col+=white*exp(-cr*cr*900./br)*2.6+cyan*exp(-cr*cr*150./br)*.55*br+blue*exp(-cr*cr*22.)*.20*br;
  col+=white*(.0011/(abs(cr-.070*br)+.0022))*smoothstep(.12,.05,cr)*.9;
  // fine anamorphic glints through the centre
  col+=cyan*(exp(-abs(p.y)*170.)*exp(-abs(p.x)*1.5)*.42+exp(-abs(p.x)*220.)*exp(-abs(p.y)*1.8)*.24);
  // listening: pressure waves closing on the nucleus
  if(ls>.01){
    float a1=n3(vec3(dir*2.4,uT*1.2))-.5+.5*(n3(vec3(dir*7.,uT*2.))-.5);
    float ph=r*5.2+uT*1.5+a1*.5;float wv=pow(.5+.5*cos(6.28318*ph*.5),12.);
    wv*=ls*smoothstep(.16,.45,r)*smoothstep(1.5,.9,r);col=col*(1.+2.6*wv)+(blue*.30+cyan*.05)*wv;
  }
  // speaking: waves leaving it
  if(spk>.01){
    float a2=n3(vec3(dir*3.,uT*2.))-.5;
    float ph=r*4.6-uT*2.6+a2*.5*uAmp;float wv=pow(.5+.5*cos(6.28318*ph*.5),9.);
    wv*=spk*(.3+uAmp)*smoothstep(.14,.4,r)*smoothstep(1.5,.7,r);col=col*(1.+2.4*wv)+(blue*.26+cyan*.05)*wv;
  }
  col*=smoothstep(2.6,1.7,r);
  gl_FragColor=vec4(col*.40,1.);
}`;
// sparks: thousands of points swirling through the volume
const PV = `
precision highp float;
attribute vec4 a;uniform vec2 uRes,uC;uniform float uR,uT,uS,uAmp,uPx;uniform vec4 uK;varying float vA;varying float vH;
void main(){
  float band=a.w;vec3 p=normalize(a.xyz);
  float shell=band<.55?mix(.90,1.04,fract(band*37.)):band<.85?mix(.22,.90,fract(band*53.)):mix(1.05,1.55,fract(band*71.));
  float fall=fract(band*91.+uT*(.16+.2*fract(band*17.)));
  shell=mix(shell,mix(1.6,.14,fall*fall),uK.x*step(.30,fract(band*29.)));
  shell+=uAmp*.07*sin(uT*7.+band*60.);
  float s=uS*(.10+.22*fract(band*13.));float c=cos(s),n=sin(s);p.xz=mat2(c,-n,n,c)*p.xz;
  p.y+=.05*sin(uT*.6+band*90.);
  p*=shell;float z=p.z*.5+.5;float f=1./(1.-p.z*.16);
  vec2 q=uC+p.xy*uR*f;
  gl_Position=vec4(q.x/uRes.x*2.-1.,1.-q.y/uRes.y*2.,0.,1.);
  float big=step(.965,fract(band*211.));
  gl_PointSize=uPx*(1.3+1.5*z+big*3.2);
  float tw=.45+.55*sin(uT*(1.+3.*fract(band*41.))+band*300.);
  vA=(.12+.85*z*z)*tw*(1.+.8*uK.y)*(1.+big*.5);vH=fract(band*61.);
}`;
const PF = `precision mediump float;varying float vA;varying float vH;
void main(){float d=length(gl_PointCoord-.5)*2.;float s=smoothstep(1.,.0,d);gl_FragColor=vec4(mix(vec3(.25,.62,1.),vec3(.88,.97,1.),vH)*s*s*vA*.8,0.);}`;
const BLUR = `precision highp float;uniform sampler2D uX;uniform vec2 uD;uniform float uCut;varying vec2 v;
void main(){vec3 c=vec3(0.);float w=0.;for(int i=-6;i<=6;i++){float f=float(i),g=exp(-f*f*.075);c+=max(texture2D(uX,v+uD*f).rgb-uCut,0.)*g;w+=g;}gl_FragColor=vec4(c/w,1.);}`;
const VUV = 'attribute vec2 a;varying vec2 v;void main(){v=a*.5+.5;gl_Position=vec4(a,0.,1.);}';
const MIX = `precision highp float;uniform sampler2D uX,uB,uB2;uniform vec2 uRes;uniform float uWarn,uOk;varying vec2 v;
void main(){
  vec3 c=texture2D(uX,v).rgb*2.5;
  c+=texture2D(uB,v).rgb*vec3(.7,1.05,1.5)*.85+texture2D(uB2,v).rgb*vec3(.35,.8,1.6)*.75;
  c=1.-exp(-c*1.05);c=pow(c,vec3(1.10,1.04,.96));
  float lu=dot(c,vec3(.30,.50,.20));
  c=mix(c,vec3(1.,.50,.22)*lu*1.45,uWarn*.72);            // error: the plasma cools to amber
  c=mix(c,vec3(.80,1.,.94)*lu*1.30+c*.25,uOk*.38);         // success: a brief whiter, cleaner glow
  c+=(fract(sin(dot(gl_FragCoord.xy,vec2(12.99,78.23)))*43758.5)-.5)/255.;
  float f=smoothstep(0.,.10,v.y)*smoothstep(1.,.93,v.y);c=max(c,0.)*f;
  gl_FragColor=vec4(c,max(c.r,max(c.g,c.b)));
}`;
class Mind {
  constructor(canvas, w, h, scale) {
    this.c = canvas; this.w = w; this.h = h;
    const gl = canvas.getContext('webgl', { alpha: true, premultipliedAlpha: true, antialias: false, depth: false, powerPreference: 'high-performance', preserveDrawingBuffer: true });
    if (!gl) throw new Error('no webgl');
    this.gl = gl;
    const prog = (v, f) => {
      const p = gl.createProgram();
      for (const [k, s] of [[gl.VERTEX_SHADER, v], [gl.FRAGMENT_SHADER, f]]) {
        const o = gl.createShader(k); gl.shaderSource(o, s); gl.compileShader(o);
        if (!gl.getShaderParameter(o, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(o) || 'shader');
        gl.attachShader(p, o);
      }
      gl.bindAttribLocation(p, 0, 'a'); gl.linkProgram(p);
      const u = {}, n = gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS);
      for (let i = 0; i < n; i++) { const q = gl.getActiveUniform(p, i).name; u[q.replace('[0]', '')] = gl.getUniformLocation(p, q); }
      return { p, u };
    };
    this.pMind = prog(VERT, MIND); this.pPts = prog(PV, PF); this.pBlur = prog(VUV, BLUR); this.pMix = prog(VUV, MIX);
    this.quad = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, this.quad);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW);
    let s = 11; const rnd = () => (s = (s * 16807) % 2147483647) / 2147483647;
    this.count = 2600; const pts = new Float32Array(this.count * 4);
    for (let i = 0; i < this.count; i++) { const y = rnd() * 2 - 1, a = rnd() * 6.28318, r = Math.sqrt(1 - y * y); pts.set([Math.cos(a) * r, y, Math.sin(a) * r, rnd()], i * 4); }
    this.pts = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, this.pts); gl.bufferData(gl.ARRAY_BUFFER, pts, gl.STATIC_DRAW);
    // tiling noise: green holds the slice above red, so one lookup gives smooth 3D noise
    const N = 256, red = new Uint8Array(N * N), px = new Uint8Array(N * N * 4);
    for (let i = 0; i < N * N; i++) red[i] = rnd() * 256;
    for (let y = 0; y < N; y++) for (let x = 0; x < N; x++) { const i = (y * N + x) * 4; px[i + 1] = red[y * N + x]; px[i] = red[((y + 17) & 255) * N + ((x + 37) & 255)]; px[i + 3] = 255; }
    this.noise = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, this.noise);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, N, N, 0, gl.RGBA, gl.UNSIGNED_BYTE, px);
    for (const [k, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.REPEAT], [gl.TEXTURE_WRAP_T, gl.REPEAT]]) gl.texParameteri(gl.TEXTURE_2D, k, v);
    this.resize(scale);
  }
  target(w, h) {
    const gl = this.gl, t = gl.createTexture(), f = gl.createFramebuffer();
    gl.bindTexture(gl.TEXTURE_2D, t); gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
    for (const [k, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, k, v);
    gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, t, 0);
    return { t, f, w, h };
  }
  resize(scale) {
    const gl = this.gl; this.scale = scale;
    for (const o of this.fb || []) { gl.deleteTexture(o.t); gl.deleteFramebuffer(o.f); }
    const w = Math.round(this.w * scale), h = Math.round(this.h * scale), q = w >> 2, r = h >> 2, q2 = w >> 3, r2 = h >> 3;
    this.c.width = w; this.c.height = h;
    this.fb = [this.target(w, h), this.target(q, r), this.target(q, r), this.target(q2, r2), this.target(q2, r2)];
  }
  /* s: {x,y,r,t,spin,amp,k:[4],fire:[[x,y,z,age]…6]} in CSS px */
  render(s) {
    const gl = this.gl, S = this.scale, [A, B, C, D, E] = this.fb;
    const use = (p, to) => { gl.useProgram(p.p); gl.bindFramebuffer(gl.FRAMEBUFFER, to ? to.f : null); gl.viewport(0, 0, to ? to.w : A.w, to ? to.h : A.h); };
    const tex = (n, t, loc) => { gl.activeTexture(gl.TEXTURE0 + n); gl.bindTexture(gl.TEXTURE_2D, t); gl.uniform1i(loc, n); };
    const tri = () => { gl.bindBuffer(gl.ARRAY_BUFFER, this.quad); gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0); gl.drawArrays(gl.TRIANGLES, 0, 3); };
    const common = (u) => { gl.uniform2f(u.uRes, A.w, A.h); gl.uniform2f(u.uC, s.x * S, s.y * S); gl.uniform1f(u.uR, s.r * S); gl.uniform1f(u.uT, s.t); gl.uniform1f(u.uS, s.spin); gl.uniform1f(u.uAmp, s.amp); gl.uniform4fv(u.uK, s.k); };
    gl.disable(gl.BLEND);
    use(this.pMind, A); common(this.pMind.u); gl.uniform4fv(this.pMind.u.uF, s.fire.flat()); tex(0, this.noise, this.pMind.u.uN); tri();
    gl.enable(gl.BLEND); gl.blendFunc(gl.ONE, gl.ONE);
    use(this.pPts, A); common(this.pPts.u); gl.uniform1f(this.pPts.u.uPx, S * Math.max(0.55, s.r / 146));
    gl.bindBuffer(gl.ARRAY_BUFFER, this.pts); gl.vertexAttribPointer(0, 4, gl.FLOAT, false, 0, 0); gl.drawArrays(gl.POINTS, 0, this.count);
    gl.disable(gl.BLEND);
    const blur = (from, to, dx, dy, cut) => { use(this.pBlur, to); tex(0, from.t, this.pBlur.u.uX); gl.uniform2f(this.pBlur.u.uD, dx, dy); gl.uniform1f(this.pBlur.u.uCut, cut); tri(); };
    blur(A, B, 1 / B.w, 0, 0.16); blur(B, C, 0, 1 / C.h, 0);
    blur(C, D, 1.6 / D.w, 0, 0); blur(D, E, 0, 1.6 / E.h, 0);
    use(this.pMix, null); gl.uniform1f(this.pMix.u.uWarn, s.warn || 0); gl.uniform1f(this.pMix.u.uOk, s.ok || 0); tex(0, A.t, this.pMix.u.uX); tex(1, C.t, this.pMix.u.uB); tex(2, E.t, this.pMix.u.uB2); tri();
  }
  free() { const x = this.gl.getExtension('WEBGL_lose_context'); if (x) x.loseContext(); }
}
