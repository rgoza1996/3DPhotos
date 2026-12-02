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
const renderer = new THREE.WebGLRenderer({antialias:true, alpha:false, preserveDrawingBuffer:true});
renderer.toneMapping=THREE.ACESFilmicToneMapping;
renderer.toneMappingExposure=1.15;
renderer.outputColorSpace=THREE.SRGBColorSpace;
renderer.setPixelRatio(Math.min(window.devicePixelRatio||1,2));
renderer.setSize(innerWidth, innerHeight);
document.getElementById('app').appendChild(renderer.domElement);
const scene = new THREE.Scene();
scene.background = new THREE.Color('#222836');
const camera = new THREE.PerspectiveCamera(45, innerWidth/innerHeight, 0.1, 100);
camera.position.set(2,2,3);
const controls = new OrbitControls(camera, renderer.domElement);
controls.enableDamping=true; controls.dampingFactor=0.08; controls.minDistance=0.4; controls.maxDistance=12.0; controls.maxPolarAngle=0.92*Math.PI;
const assetContainer = new THREE.Group(); scene.add(assetContainer);
let assetCenter = new THREE.Vector3(0, 0.8, 0);
let frameDist = 3;
const lightingRig = new THREE.Group();
const hemi = new THREE.HemisphereLight(0xdbeafe,0x334155,1.0);
const keyLight = new THREE.DirectionalLight(0xfff7ed,1.8);
keyLight.position.set(4,6,4);
const fillLight = new THREE.DirectionalLight(0xbfdbfe,1.0);
fillLight.position.set(-4,3,2);
const rimLight = new THREE.DirectionalLight(0xe0f2fe,1.4);
rimLight.position.set(0,4,-5);
lightingRig.add(hemi,keyLight,fillLight,rimLight); scene.add(lightingRig);
let gridHelper = new THREE.GridHelper(4, 8, 0x444444, 0x222222); scene.add(gridHelper);
function frameAsset(box){
  const center = box.getCenter(new THREE.Vector3());
  const sphere = box.getBoundingSphere(new THREE.Sphere());
  const r = sphere.radius || 0;
  result_position_adjust: {
    // place asset so bottom rests near y=0
    // result is already added to assetContainer; shift via assetContainer position
    // We shift the container's children collectively by adjusting container position
    // Simpler: move assetContainer position so that box.min.y becomes 0
    // Note: box was computed after adding to container, so container offset is 0.
    // Apply offset to assetContainer.
    assetContainer.position.y -= box.min.y;
  }
  assetContainer.updateMatrixWorld(true);
  const newBox = new THREE.Box3().setFromObject(assetContainer);
  const newCenter = newBox.getCenter(new THREE.Vector3());
  assetCenter = newCenter;
  frameDist = Math.max(r*2.6, 1.2);
}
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
    assetContainer.position.set(0, 0, 0); assetContainer.rotation.set(0, 0, 0); assetContainer.scale.set(1, 1, 1); assetContainer.updateMatrixWorld(true);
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
    frameAsset(box);
    setCameraView('three_quarter');
    send({type:'assetLoaded', requestSeq, stats:{meshCount, triangleCount: Math.round(triCount), boundingSize:[size.x,size.y,size.z]}, executionMs: execMs});
  }catch(e){ send({type:'sandboxError', requestSeq, code:'RUNTIME_EXCEPTION', message:String(e).slice(0,300)}); }
}
function setCameraView(preset){
  const c = assetCenter;
  if(preset==='front') camera.position.set(c.x, c.y, c.z+frameDist);
  else if(preset==='back') camera.position.set(c.x, c.y, c.z-frameDist);
  else if(preset==='side') camera.position.set(c.x+frameDist, c.y, c.z);
  else if(preset==='top') camera.position.set(c.x, c.y+frameDist, c.z+0.001);
  else if(preset==='three_quarter') camera.position.set(c.x+frameDist*0.707, c.y+frameDist*0.5, c.z+frameDist*0.707);
  else if(preset==='reset') camera.position.set(c.x+frameDist*0.707, c.y+frameDist*0.5, c.z+frameDist*0.707);
  camera.lookAt(assetCenter); controls.target.copy(assetCenter); controls.update();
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
function captureSnapshots(requestSeq, angles, size){
  const savedPos = camera.position.clone();
  const savedTarget = controls.target.clone();
  const savedAspect = camera.aspect;
  const savedSize = new THREE.Vector2();
  renderer.getSize(savedSize);
  const snapSize = size || 384;
  try {
    const src = renderer.domElement;
    if (src.width < snapSize || src.height < snapSize) {
      renderer.setSize(768, 768, false);
      camera.aspect = 1;
      camera.updateProjectionMatrix();
    }
    let offCanvas = document.getElementById('snapshotOffscreen');
    if(!offCanvas || offCanvas.tagName !== 'CANVAS'){
      offCanvas = document.createElement('canvas');
      offCanvas.width = snapSize;
      offCanvas.height = snapSize;
      offCanvas.id = 'snapshotOffscreen';
      offCanvas.style.display = 'none';
      document.getElementById('app').appendChild(offCanvas);
    } else {
      offCanvas.width = snapSize;
      offCanvas.height = snapSize;
    }
    const ctx = offCanvas.getContext('2d');
    const list = (angles && angles.length) ? angles : ["front","three_quarter","side","top"];
    const snapshots = [];
    for(const angle of list){
      setCameraView(angle);
      controls.update();
      renderer.render(scene,camera);
      const sw = src.width;
      const sh = src.height;
      if (sw < 10 || sh < 10) throw new Error('snapshot source canvas too small: ' + sw + 'x' + sh);
      const side = Math.min(sw, sh);
      const sx = (sw - side)/2;
      const sy = (sh - side)/2;
      let base64 = '';
      try {
        ctx.drawImage(src, sx, sy, side, side, 0, 0, snapSize, snapSize);
        const dataUrl = offCanvas.toDataURL('image/jpeg', 0.82);
        base64 = dataUrl.split(',')[1] || '';
        if (!base64) throw new Error('empty 2d snapshot');
      } catch (e2) {
        const dataUrl = src.toDataURL('image/jpeg', 0.82);
        base64 = dataUrl.split(',')[1] || '';
        if (!base64) throw e2;
      }
      snapshots.push({angle, base64Jpeg: base64});
    }
    send({type:'snapshotsReady', requestSeq, snapshots});
  } catch(e) {
    send({type:'sandboxError', requestSeq, code:'CAPTURE_FAILED', message:String(e).slice(0,300)});
  } finally {
    camera.position.copy(savedPos);
    controls.target.copy(savedTarget);
    camera.aspect = savedAspect;
    camera.updateProjectionMatrix();
    renderer.setSize(savedSize.x, savedSize.y, true);
    controls.update();
    renderer.render(scene,camera);
  }
}
function isLightHex(hex){
  try {
    const c = new THREE.Color(hex);
    return (0.299*c.r + 0.587*c.g + 0.114*c.b) > 0.6;
  } catch(_){ return false; }
}
function handleMessage(msg){
  if(!msg || typeof msg.type !== 'string') return;
  if(msg.type==='loadAsset') loadAsset(msg.code, msg.requestSeq);
  else if(msg.type==='resetCamera'){ setCameraView('three_quarter'); }
  else if(msg.type==='setCameraView') setCameraView(msg.preset);
  else if(msg.type==='setBackground'){
    scene.background=new THREE.Color(msg.backgroundHex);
    const light = isLightHex(msg.backgroundHex);
    const centerColor = light ? 0xCBD5E1 : 0x444444;
    const gridColor = light ? 0xE2E8F0 : 0x222222;
    try {
      scene.remove(gridHelper);
      gridHelper.geometry.dispose();
      gridHelper.material.dispose();
      gridHelper = new THREE.GridHelper(4, 8, centerColor, gridColor);
      scene.add(gridHelper);
    } catch(_){}
  }
  else if(msg.type==='exportGlb') exportGlb(msg.exportId, msg.requestSeq);
  else if(msg.type==='captureSnapshots') captureSnapshots(msg.requestSeq, msg.angles, msg.size);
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
