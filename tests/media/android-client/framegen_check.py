# SPDX-License-Identifier: AGPL-3.0-only
"""使用已有 ANGLE 离屏执行生产 GLSL；仅手动运行，不安装依赖或创建窗口。"""
from pathlib import Path
import ctypes as C, os, re, json
import numpy as np
import argparse, atexit
parser=argparse.ArgumentParser(description=__doc__)
parser.add_argument('--angle-directory',required=True,type=Path)
parser.add_argument('--output',required=True,type=Path)
parser.add_argument('--compile-only',action='store_true')
args=parser.parse_args()
ROOT=Path(__file__).resolve().parents[3]
OUT=args.output
OUT.mkdir(parents=True,exist_ok=True)
DLL=args.angle_directory

dll_dir=os.add_dll_directory(str(DLL))
egl=C.WinDLL(str(DLL/'libEGL.dll'));gl=C.WinDLL(str(DLL/'libGLESv2.dll'))
I=C.c_int;U=C.c_uint;F=C.c_float;P=C.c_void_p

def bind(lib,name,restype,*args):
 fn=getattr(lib,name);fn.restype=restype;fn.argtypes=args;return fn
getDisplay=bind(egl,'eglGetDisplay',P,P)
initialize=bind(egl,'eglInitialize',U,P,C.POINTER(I),C.POINTER(I))
choose=bind(egl,'eglChooseConfig',U,P,C.POINTER(I),C.POINTER(P),I,C.POINTER(I))
createContext=bind(egl,'eglCreateContext',P,P,P,P,C.POINTER(I))
createSurface=bind(egl,'eglCreatePbufferSurface',P,P,P,C.POINTER(I))
makeCurrent=bind(egl,'eglMakeCurrent',U,P,P,P,P)
getProc=bind(egl,'eglGetProcAddress',P,C.c_char_p)
platform=C.WINFUNCTYPE(P,U,P,C.POINTER(I))(getProc(b'eglGetPlatformDisplayEXT'))
display=platform(0x3202,None,(I*3)(0x3203,0x3450,0x3038))
major=I();minor=I();assert initialize(display,C.byref(major),C.byref(minor))
configs=(P*1)();count=I()
attrs=(I*13)(0x3040,0x40,0x3033,1,0x3024,8,0x3023,8,0x3022,8,0x3021,8,0x3038)
assert choose(display,attrs,configs,1,C.byref(count)) and count.value
context=createContext(display,configs[0],None,(I*5)(0x3098,3,0x30FB,1,0x3038));assert context
surface=createSurface(display,configs[0],(I*5)(0x3057,320,0x3056,192,0x3038));assert surface
assert makeCurrent(display,surface,surface,context)
getString=bind(gl,'glGetString',C.c_char_p,U)
device=getString(0x1F01).decode()
print('GL:',getString(0x1F02).decode(),device)
def cleanup():
 makeCurrent(display,None,None,None)
 bind(egl,'eglDestroySurface',U,P,P)(display,surface)
 bind(egl,'eglDestroyContext',U,P,P)(display,context)
 bind(egl,'eglTerminate',U,P)(display)
atexit.register(cleanup)
createShader=bind(gl,'glCreateShader',U,U);source=bind(gl,'glShaderSource',None,U,I,C.POINTER(C.c_char_p),P)
compileShader=bind(gl,'glCompileShader',None,U);shaderIv=bind(gl,'glGetShaderiv',None,U,U,C.POINTER(I))
shaderLog=bind(gl,'glGetShaderInfoLog',None,U,I,P,P)
createProgram=bind(gl,'glCreateProgram',U);attach=bind(gl,'glAttachShader',None,U,U)
link=bind(gl,'glLinkProgram',None,U);programIv=bind(gl,'glGetProgramiv',None,U,U,C.POINTER(I))
programLog=bind(gl,'glGetProgramInfoLog',None,U,I,P,P);use=bind(gl,'glUseProgram',None,U)
location=bind(gl,'glGetUniformLocation',I,U,C.c_char_p)
u1i=bind(gl,'glUniform1i',None,I,I);u1f=bind(gl,'glUniform1f',None,I,F)
u2f=bind(gl,'glUniform2f',None,I,F,F);u2i=bind(gl,'glUniform2i',None,I,I,I)
genTex=bind(gl,'glGenTextures',None,I,C.POINTER(U));bindTex=bind(gl,'glBindTexture',None,U,U)
texStorage=bind(gl,'glTexStorage2D',None,U,I,U,I,I);texParam=bind(gl,'glTexParameteri',None,U,U,I)
texSub=bind(gl,'glTexSubImage2D',None,U,I,I,I,I,I,U,U,P)
active=bind(gl,'glActiveTexture',None,U);genFbo=bind(gl,'glGenFramebuffers',None,I,C.POINTER(U))
bindFbo=bind(gl,'glBindFramebuffer',None,U,U);attachTex=bind(gl,'glFramebufferTexture2D',None,U,U,U,U,I)
viewport=bind(gl,'glViewport',None,I,I,I,I);draw=bind(gl,'glDrawArrays',None,U,I,I)
bindImage=bind(gl,'glBindImageTexture',None,U,U,I,U,I,U,U)
dispatch=bind(gl,'glDispatchCompute',None,U,U,U);barrier=bind(gl,'glMemoryBarrier',None,U)
genBuf=bind(gl,'glGenBuffers',None,I,C.POINTER(U));bindBuf=bind(gl,'glBindBuffer',None,U,U)
bufData=bind(gl,'glBufferData',None,U,C.c_ssize_t,P,U);bindBase=bind(gl,'glBindBufferBase',None,U,U,U)
read=bind(gl,'glReadPixels',None,I,I,I,I,U,U,P);error=bind(gl,'glGetError',U)

def check():
 e=error();assert not e,hex(e)

def program(*shaders):
 result=createProgram()
 for kind,text in shaders:
  sh=createShader(kind);b=text.encode();ptr=C.c_char_p(b);source(sh,1,C.byref(ptr),None);compileShader(sh)
  ok=I();shaderIv(sh,0x8B81,C.byref(ok))
  if not ok.value:
   buf=C.create_string_buffer(16384);shaderLog(sh,16384,None,buf);raise RuntimeError(buf.value.decode())
  attach(result,sh)
 link(result);ok=I();programIv(result,0x8B82,C.byref(ok))
 if not ok.value:
  buf=C.create_string_buffer(16384);programLog(result,16384,None,buf);raise RuntimeError(buf.value.decode())
 return result

core=ROOT/'androidApp/src/main/kotlin/io/github/ivorisnoob/smoothmotion/core'
text=(core/'ComputeMotionEngine.kt').read_text();extras=(core/'GapWarp.kt').read_text()
raw={m.group(1):(m.group(2) or '',m.group(3)) for m in re.finditer(r'(?:const )?val (\w+) = (.*?)"""([\s\S]*?)"""',text+'\n'+extras)}
constants={'HEADER':'#version 310 es\n'}
def shader(name):
 if name in constants:return constants[name]
 prefix,body=raw[name]
 constants[name]=''.join(shader(n.strip()) for n in prefix.split('+') if n.strip())+body
 return constants[name]
VERT='#version 310 es\nout vec2 vTexCoord; void main(){vTexCoord=vec2(float((gl_VertexID<<1)&2),float(gl_VertexID&2));gl_Position=vec4(vTexCoord*2.0-1.0,0,1);}'
programs={}
for name in ('LUMA','NORMALIZE','SEARCH','MEDIAN','FIELD','PREP','SCENE','PHASE','GAP_MAP','GAP_WARP'):
 code=shader(name)
 if name.startswith('GAP_'):code=shader('HEADER')+shader('COMPUTE_PRECISION' if name=='GAP_MAP' else 'FRAGMENT_PRECISION')+code
 programs[name]=program((0x91B9,code)) if 'local_size_x' in code else program((0x8B31,VERT),(0x8B30,code))
copy_source=(ROOT/'androidApp/src/main/kotlin/io/github/chenming0v0/oreach/android/media/client/concealment/GapEgl.kt').read_text()
copy_shaders=dict(re.findall(r'private const val (\w+) = """([\s\S]*?)"""',copy_source))
for name in ('TEXTURE','EXTERNAL'):
 program((0x8B31,copy_shaders['VERTEX']),(0x8B30,copy_shaders[name]))
print('Compiled production shaders:',len(programs)+2)
programs['LEGACY']=program((0x8B31,VERT),(0x8B30,shader('HEADER')+shader('FRAGMENT_PRECISION')+'\nuniform sampler2D uCur;\nuniform sampler2D uBack;\nuniform sampler2D uFore;\nuniform sampler2D uMagnitude;\nuniform sampler2D uState;\nuniform vec2 uLevel;\nuniform float uLead;\nin vec2 vTexCoord;\nout vec4 outColor;\n\nvec2 grid(vec2 uv) {\n    return uv * uLevel / (8.0 * vec2(textureSize(uBack, 0)));\n}\nvoid main() {\n    if (texelFetch(uState, ivec2(0), 0).a > 0.5) {\n        outColor = vec4(0.0);\n        return;\n    }\n    vec2 g = grid(vTexCoord);\n    vec2 back = texture(uBack, g).xy;\n    vec2 source = vTexCoord + back * uLead / uLevel;\n    vec2 previous = source + back / uLevel;\n    vec2 forward = texture(uFore, grid(previous)).xy;\n    float cost = texture(uMagnitude, grid(source)).g / 255.0;\n    float confidence = (1.0 - smoothstep(0.25, 0.8, cost))\n                     * (1.0 - smoothstep(1.0, 4.0, length(back + forward)));\n    float alpha = confidence * smoothstep(0.12, 0.6, length(back) * uLead);\n    if (any(lessThan(source, vec2(0.0))) || any(greaterThan(source, vec2(1.0)))) alpha = 0.0;\n    outColor = vec4(texture(uCur, source).rgb * alpha, alpha);\n}\n'))

def tex(w,h,fmt=0x881A,linear=True):
 ident=U();genTex(1,C.byref(ident));bindTex(0x0DE1,ident)
 texStorage(0x0DE1,1,fmt,w,h)
 for pname,param in ((0x2801,0x2601 if linear else 0x2600),(0x2800,0x2601 if linear else 0x2600),(0x2802,0x812F),(0x2803,0x812F)):texParam(0x0DE1,pname,param)
 fbo=U();genFbo(1,C.byref(fbo));bindFbo(0x8D40,fbo);attachTex(0x8D40,0x8CE0,0x0DE1,ident,0)
 return dict(id=ident.value,fbo=fbo.value,w=w,h=h,fmt=fmt)
def upload(t,data,fmt=0x1908,kind=0x1406):
 data=np.ascontiguousarray(data);bindTex(0x0DE1,t['id']);texSub(0x0DE1,0,0,0,t['w'],t['h'],fmt,kind,data.ctypes.data)
def uniform(p,name,value):
 loc=location(p,name.encode())
 if loc<0:return
 if isinstance(value,dict):raise RuntimeError(name)
 if isinstance(value,tuple):
  (u2i if isinstance(value[0],int) else u2f)(loc,*value)
 elif isinstance(value,int):u1i(loc,value)
 else:u1f(loc,value)
def run(name,output=None,samplers=None,uniforms=None,images=None,groups=None):
 p=programs[name];use(p)
 for unit,(key,t) in enumerate((samplers or {}).items()):active(0x84C0+unit);bindTex(0x0DE1,t['id']);uniform(p,key,unit)
 for key,value in (uniforms or {}).items():uniform(p,key,value)
 for unit,t in (images or {}).items():bindImage(unit,t['id'],0,0,0,0x88B9,t['fmt'])
 if groups:
  dispatch(*groups,1);barrier(0xFFFFFFFF)
 else:
  bindFbo(0x8D40,output['fbo']);viewport(0,0,output['w'],output['h']);draw(4,0,3)
 check()
def readtex(t):
 result=np.zeros((t['h'],t['w'],4),np.uint8);bindFbo(0x8D40,t['fbo']);read(0,0,t['w'],t['h'],0x1908,0x1401,result.ctypes.data);check();return result

def predict(a,b,lead=1.0,limit=160,baseline=False):
 h,w,_=a.shape
 previous=tex(w,h,0x8058);current=tex(w,h,0x8058);upload(previous,a,kind=0x1401);upload(current,b,kind=0x1401)
 sizes=[];scale=min(1,limit/max(w,h));lw=max(16,round(w*scale));lh=max(16,round(h*scale))
 while True:
  sizes.append((lw,lh))
  if max(lw,lh)<=40:break
  lw=max(8,(lw+1)//2);lh=max(8,(lh+1)//2)
 refs=[];curs=[];filtF=[];filtB=[]
 for source,target in ((previous,refs),(current,curs)):
  for k,(lw,lh) in enumerate(sizes):
   scratch=tex(lw,lh,0x8229);image=tex(lw,lh,0x822B)
   ratio=max(w/lw,h/lh) if k==0 else 2
   run('LUMA',scratch,{'uTex':source if k==0 else target[-1]}, {'uFromLuma':int(k!=0),'uDstTexel':(1./lw,1./lh),'uTaps':max(2,min(8,int(np.ceil(ratio/2))))})
   run('NORMALIZE',image,{'uLuma':scratch},{'uTexel':(1./lw,1./lh)})
   target.append(image)
 for lw,lh in sizes:filtF.append(tex((lw+7)//8,(lh+7)//8));filtB.append(tex((lw+7)//8,(lh+7)//8))
 for k in reversed(range(len(sizes))):
  lw,lh=sizes[k];gw=(lw+7)//8;gh=(lh+7)//8
  radius=8 if k==len(sizes)-1 else 2 if k==len(sizes)-2 else 1
  for src,dst,filtered in ((refs,curs,filtF),(curs,refs,filtB)):
   raw=tex(gw,gh)
   run('SEARCH',samplers={'uSrc':src[k],'uDst':dst[k],'uCoarse':filtered[k+1] if k+1<len(sizes) else filtered[k], 'uTemporal':filtered[0]},uniforms={'uHasCoarse':int(k+1<len(sizes)),'uHasTemporal':0,'uRadius':radius,'uTemporalScale':float(lw/sizes[0][0]),'uTemporalPx':(filtF[0]['w']*8.,filtF[0]['h']*8.),'uLambda':0.006},images={0:raw},groups=(gw,gh))
   run('MEDIAN',samplers={'uField':raw},images={0:filtered[k]},groups=((gw+7)//8,(gh+7)//8))
 lw,lh=sizes[0];gw=filtF[0]['w'];gh=filtF[0]['h'];groups=((gw+7)//8,(gh+7)//8)
 forward=tex(gw,gh,0x8814,False);backward=tex(gw,gh,0x8814,False)
 for field,own,other,out in ((filtF[0],refs[0],curs[0],forward),(filtB[0],curs[0],refs[0],backward)):
  run('FIELD',samplers={'uField':field,'uOwn':own,'uOther':other},uniforms={'uLumaPx':(float(lw),float(lh)),'uDiag':float(int(np.hypot(lw,lh)))},images={0:out},groups=groups)
 motion=tex(gw,gh,0x8814,False);mag=tex(gw,gh,0x881A,False)
 run('PREP',samplers={'uForward':forward,'uBackward':backward},uniforms={'uGrid':(gw,gh),'uMotionGrid':(gw,gh),'uFramePx':(float(lw),float(lh)),'uBlock':8.,'uStep':8.,'uAreaScale':100./15000.},images={0:motion,1:mag},groups=groups)
 stateBuffer=U();genBuf(1,C.byref(stateBuffer));bindBuf(0x90D2,stateBuffer);zeros=(I*4)();bufData(0x90D2,16,zeros,0x88E8);bindBase(0x90D2,0,stateBuffer)
 run('SCENE',samplers={'uForward':forward,'uBackward':backward},uniforms={'uGrid':(gw,gh),'uBlockArea':64.},groups=(1,1))
 state=tex(1,1,0x881A,False)
 run('PHASE',uniforms={'uRawPhase':256.,'uStep256':256.,'uAdaptive':1},images={0:state},groups=(1,1))
 maptex=tex(lw,lh,0x881A,False)
 run('GAP_MAP',samplers={'uBack':filtB[0],'uFore':filtF[0],'uMagnitude':mag,'uState':state},uniforms={'uLevel':(float(lw),float(lh)),'uLead':float(lead)},images={0:maptex},groups=((lw+7)//8,(lh+7)//8))
 result=tex(w,h,0x8058)
 run('GAP_WARP',result,{'uCur':current,'uPrev':previous,'uMap':maptex},{'uLead':float(lead)})
 actual=readtex(result)
 if baseline:
  run('LEGACY',result,{'uCur':current,'uBack':filtB[0],'uFore':filtF[0],'uMagnitude':mag,'uState':state},{'uLevel':(float(lw),float(lh)),'uLead':float(lead)})
  legacy=readtex(result).astype(float)
  legacy[:,:,:3]+=b[:,:,:3]*(1-legacy[:,:,3:4]/255.)
  legacy[:,:,3]=255
  return actual,np.clip(legacy,0,255).astype(np.uint8)
 return actual

if __name__=='__main__':
 import sys
 if not args.compile_only:
  y,x=np.mgrid[:96,:160]
  def shifted(dx):
   sx=x-dx;v=np.clip(125+50*np.sin(sx*.17+y*.19)+42*np.cos(sx*.31-y*.07)+25*np.sin(sx*.27+y*.29),0,255).astype(np.uint8)
   return np.dstack([v,v,v,np.full_like(v,255)])
  a,b,truth=shifted(0),shifted(4),shifted(8)
  result=predict(a,b); crop=np.s_[16:-16,24:-24,:3]
  held=np.mean(abs(b[crop].astype(float)-truth[crop]));generated=np.mean(abs(result[crop].astype(float)-truth[crop]))
  report={'device':device,'translation':dict(held=float(held),generated=float(generated),ratio=float(generated/held))}
  print('translation',report['translation']);assert generated<held*.65
  assert np.array_equal(predict(b,b),b)
  black=np.zeros_like(b);black[:,:,3]=255;white=np.full_like(b,255)
  assert np.array_equal(predict(black,white),white)
  yy,xx=np.mgrid[:96,:160]
  def panel(dx):
   bg=np.clip(35+5*np.sin(xx*.3)+5*np.cos(yy*.2),0,255).astype(np.uint8)
   image=np.dstack([bg,bg,bg,np.full_like(bg,255)])
   left=32+dx
   ly,lx=np.mgrid[:48,:64]
   value=np.clip(160+45*np.sin(lx*.28+ly*.16)+30*np.cos(lx*.18-ly*.26),0,255).astype(np.uint8)
   image[24:72,left:left+64,:3]=value[:,:,None]
   return image
  a,b,truth=panel(0),panel(8),panel(16)
  result,legacy=predict(a,b,baseline=True)
  roi=np.s_[16:80,24:120,:3]
  def mae(image):return float(np.mean(abs(image[roi].astype(float)-truth[roi])))
  report['panel']=dict(held=mae(b),legacy=mae(legacy),generated=mae(result))
  print('panel',report['panel'])
  from PIL import Image
  Image.fromarray(np.concatenate([a,b,truth,legacy,result],axis=1)).save(OUT/'framegen-panel.png')
  assert mae(result)<mae(b)
  assert mae(result)<=mae(legacy)
  from PIL import ImageDraw
  canvas=Image.new('RGBA',(320,192),(32,32,32,255))
  painter=ImageDraw.Draw(canvas)
  painter.text((15,20),'Static desktop text 0123456789',fill=(240,240,240,255))
  painter.rectangle((12,50,302,52),fill=(255,255,255,255))
  still=np.array(canvas)
  assert np.array_equal(predict(still,still),still)
  report['static_text_exact']=True
  report['static_texture_exact']=True
  report['scene_cut_exact']=True
  (OUT/'report.json').write_text(json.dumps(report,indent=2)+'\n',encoding='utf-8')
  print('PASS: production shaders, translation, static text, scene cut, moving panel')
