# Re-encode GLB images as JPEG (base color q, normal/MR q), optional max size per slot. Rebuilds the binary buffer.
import json,struct,sys,io
from PIL import Image
src,dst=sys.argv[1],sys.argv[2]
sizes={'baseColorTexture':2048,'normalTexture':1024,'metallicRoughnessTexture':1024}
d=open(src,'rb').read()
jl=struct.unpack('<I',d[12:16])[0]; j=json.loads(d[20:20+jl]); bo=20+jl; bl=struct.unpack('<I',d[bo:bo+4])[0]; b=d[bo+8:bo+8+bl]
slot={}
for m in j['materials']:
  pbr=m.get('pbrMetallicRoughness',{})
  for k in ('baseColorTexture','metallicRoughnessTexture'):
    if k in pbr: slot[j['textures'][pbr[k]['index']]['source']]=k
  if 'normalTexture' in m: slot[j['textures'][m['normalTexture']['index']]['source']]='normalTexture'
newdata={}
for i,img in enumerate(j['images']):
  bv=j['bufferViews'][img['bufferView']]; raw=b[bv.get('byteOffset',0):bv.get('byteOffset',0)+bv['byteLength']]
  im=Image.open(io.BytesIO(raw)).convert('RGB'); s=sizes.get(slot.get(i),1024)
  if im.width>s: im=im.resize((s,s),Image.LANCZOS)
  o=io.BytesIO(); im.save(o,'JPEG',quality=90 if slot.get(i)=='baseColorTexture' else 92,optimize=True); newdata[img['bufferView']]=o.getvalue(); img['mimeType']='image/jpeg'
  print(i,slot.get(i),im.size,len(raw),'->',len(o.getvalue()))
out=bytearray()
for k,bv in enumerate(j['bufferViews']):
  data=newdata.get(k) or b[bv.get('byteOffset',0):bv.get('byteOffset',0)+bv['byteLength']]
  while len(out)%4: out.append(0)
  bv['byteOffset']=len(out); bv['byteLength']=len(data); out+=data
while len(out)%4: out.append(0)
j['buffers'][0]['byteLength']=len(out)
js=json.dumps(j,separators=(',',':')).encode()
while len(js)%4: js+=b' '
total=12+8+len(js)+8+len(out)
open(dst,'wb').write(struct.pack('<III',0x46546C67,2,total)+struct.pack('<II',len(js),0x4E4F534A)+js+struct.pack('<II',len(out),0x004E4942)+out)
