import * as THREE from 'three';
import { OrbitControls } from './vendor/OrbitControls.js';
import { GLTFExporter } from './vendor/GLTFExporter.js';
const bridge = globalThis.threedphotosBridge;
try { delete globalThis.threedphotosBridge; } catch(_){}
try { globalThis.threedphotosBridge = undefined; } catch(_){}
try { globalThis.fetch = undefined; globalThis.XMLHttpRequest = undefined; globalThis.WebSocket = undefined; globalThis.EventSource = undefined; globalThis.localStorage = undefined; globalThis.sessionStorage = undefined; globalThis.indexedDB = undefined; } catch(_){}
const safeDocument = Object.freeze({ createElement: (tag)=> { if(tag!=='canvas') throw new Error('only canvas'); return document.createElement('canvas'); } });
const capturedBridge = bridge;
try { Object.defineProperty(globalThis, 'threedphotosBridge', { value: undefined, configurable: false, writable: false }); } catch(_){}
function bridgeSend(msg){
  try {
    if (capturedBridge && capturedBridge.postMessage) capturedBridge.postMessage(JSON.stringify(msg));
  } catch(_){}
  try { window.parent.postMessage(JSON.stringify(msg), '*'); } catch(_){}
}
const renderer = new THREE.WebGLRenderer({ antialias:true, alpha:true });
renderer.setSize(innerWidth, innerHeight);
document.getElementById('app').appendChild(renderer.domElement);
const scene = new THREE.Scene();
scene.background = new THREE.Color('#181C24');
const camera = new THREE.PerspectiveCamera(45, innerWidth/innerHeight, 0.1, 100);
camera.position.set(2,2,3);
const controls = new OrbitControls(camera, renderer.domElement);
controls.enableDamping=true; controls.dampingFactor=0.08; controls.minDistance=0.4; controls.maxDistance=12.0; controls.maxPolarAngle=0.92*Math.PI;
const assetContainer = new THREE.Group(); scene.add(assetContainer);
const lightingRig = new THREE.Group();
const hemi = new THREE.HemisphereLight(0xffffff,0x444444,0.9);
const dir = new THREE.DirectionalLight(0xffffff,1.2);
dir.position.set(3,5,2);
lightingRig.add(hemi,dir); scene.add(lightingRig);
const gridHelper = new THREE.GridHelper(4, 8, 0x444444, 0x222222); scene.add(gridHelper);
function send(msg){ if(capturedBridge && capturedBridge.postMessage) capturedBridge.postMessage(JSON.stringify(msg)); }
function disposeTree(root){
  root.traverse(o=>{
    if(o.geometry) o.geometry.dispose();
    if(o.material){
      const mats=Array.isArray(o.material)?o.material:[o.material];
      mats.forEach(m=>{
        ['map','normalMap','roughnessMap','metalnessMap','emissiveMap','aoMap','alphaMap','bumpMap','displacementMap','envMap','lightMap','specularMap'].forEach(k=>{ if(m[k]) m[k].dispose(); });
        m.dispose();
      });
    }
  });
}
function loadAsset(code, requestSeq){
  const start=performance.now();
  try{
    const fn = new Function('THREE','document','window','self','fetch','XMLHttpRequest','WebSocket','EventSource','localStorage','sessionStorage','indexedDB', "\"use strict\";\n" + code + "\nreturn createAsset(THREE);");
    const result = fn(THREE, safeDocument, undefined, undefined, undefined, undefined, undefined, undefined, undefined, undefined, undefined);
    disposeTree(assetContainer); assetContainer.clear();
    if(!result || (!result.isGroup && !result.isMesh)) { send({type:'sandboxError', requestSeq, code:'INVALID_ASSET_RETURN', message:'bad return'}); return; }
    assetContainer.add(result);
    let meshCount=0, triCount=0, texCount=0;
    result.traverse(o=>{
      if(o.isMesh){
        meshCount++;
        const g=o.geometry;
        if(g.index) triCount+=g.index.count/3;
        else if(g.attributes && g.attributes.position) triCount+=g.attributes.position.count/3;
        if(o.material){ const mats=Array.isArray(o.material)?o.material:[o.material]; mats.forEach(m=>{ if(m.map) texCount++; }); }
      }
    });
    if(meshCount>500 || triCount>200000 || texCount>16){ disposeTree(assetContainer); assetContainer.clear(); send({type:'sandboxError', requestSeq, code:'RESOURCE_LIMIT_EXCEEDED', message:'too big'}); return; }
    const box=new THREE.Box3().setFromObject(result);
    if(!isFinite(box.min.x) || box.isEmpty()){ disposeTree(assetContainer); assetContainer.clear(); send({type:'sandboxError', requestSeq, code:'EMPTY_ASSET', message:'empty'}); return; }
    const size=box.getSize(new THREE.Vector3());
    const execMs=Math.round(performance.now()-start);
    if(execMs > 3000){ disposeTree(assetContainer); assetContainer.clear(); send({type:'sandboxError', requestSeq, code:'EXECUTION_TIMEOUT', message:'timeout'}); return; }
    send({type:'assetLoaded', requestSeq, stats:{meshCount, triangleCount: Math.round(triCount), boundingSize:[size.x,size.y,size.z]}, executionMs: execMs});
  }catch(e){ send({type:'sandboxError', requestSeq, code:'RUNTIME_EXCEPTION', message:String(e).slice(0,300)}); }
}
function setCameraView(preset){
  const d=3;
  if(preset==='front') camera.position.set(0,1.5,d);
  else if(preset==='back') camera.position.set(0,1.5,-d);
  else if(preset==='top') camera.position.set(0,4,0.001);
  else if(preset==='side') camera.position.set(d,1.5,0);
  camera.lookAt(0,0.8,0); controls.update();
}
async function exportGlb(exportId, requestSeq){
  try{
    const exporter=new GLTFExporter();
    const result=await exporter.parseAsync(assetContainer, {binary:true, onlyVisible:true});
    const bytes=new Uint8Array(result);
    if(bytes.length>25165824){ send({type:'exportError', exportId, code:'TOO_LARGE', message:'>24MiB'}); return; }
    const chunkBytes=196608;
    const total=Math.ceil(bytes.length/chunkBytes);
    for(let i=0;i<total;i++){
      const slice=bytes.slice(i*chunkBytes, (i+1)*chunkBytes);
      let binary=''; const step=16384;
      for(let j=0;j<slice.length;j+=step){ binary+=String.fromCharCode.apply(null, slice.subarray(j, j+step)); }
      const b64=btoa(binary);
      send({type:'exportChunk', exportId, index:i, totalChunks:total, base64Slice:b64});
    }
    send({type:'exportComplete', exportId, byteLength:bytes.length, totalChunks:total});
  }catch(e){ send({type:'exportError', exportId, code:'EXPORT_FAILED', message:String(e).slice(0,300)}); }
}
function handleMessage(msg){
  if(!msg || typeof msg.type !== 'string') return;
  if(msg.type==='loadAsset') loadAsset(msg.code, msg.requestSeq);
  else if(msg.type==='resetCamera'){ camera.position.set(2,2,3); controls.update(); }
  else if(msg.type==='setCameraView') setCameraView(msg.preset);
  else if(msg.type==='setBackground'){ scene.background=new THREE.Color(msg.backgroundHex); }
  else if(msg.type==='exportGlb') exportGlb(msg.exportId, msg.requestSeq);
}
// Dual listener: WebViewCompat.addWebMessageListener via bridge.onmessage AND window message for local verification
try {
  if (capturedBridge) {
    const prev = capturedBridge.onmessage;
    capturedBridge.onmessage = (ev)=>{ try{ handleMessage(typeof ev.data==='string'? JSON.parse(ev.data): ev.data);}catch(_){} if(prev) try{prev(ev);}catch(_){} };
  }
} catch(_){}
window.addEventListener('message', (ev)=>{
  let msg; try{ msg= typeof ev.data==='string'? JSON.parse(ev.data): ev.data; }catch(_){ return; }
  if (ev.source !== window.parent && ev.source !== window) return;
  handleMessage(msg);
});
window.addEventListener('resize', ()=>{
  try {
    camera.aspect = window.innerWidth / window.innerHeight;
    camera.updateProjectionMatrix();
    renderer.setSize(window.innerWidth, window.innerHeight);
  } catch(_){}
});
renderer.setAnimationLoop(()=>{ controls.update(); renderer.render(scene,camera); });
send({type:'sandboxReady', protocolVersion:'1.0', threeVersion: THREE.REVISION});
