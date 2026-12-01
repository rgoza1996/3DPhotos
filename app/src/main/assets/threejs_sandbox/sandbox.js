// P0 placeholder - will be replaced with full CSP sandbox in P2
const bridge = globalThis.threedphotosBridge;
try{ delete globalThis.threedphotosBridge; }catch(_){}
try{ globalThis.threedphotosBridge = undefined; }catch(_){}
try{ globalThis.fetch = undefined; globalThis.XMLHttpRequest = undefined; globalThis.WebSocket = undefined; globalThis.EventSource = undefined; globalThis.localStorage = undefined; globalThis.sessionStorage = undefined; globalThis.indexedDB = undefined; }catch(_){}
import * as THREE from 'three';
console.log("sandbox placeholder", THREE.REVISION);
