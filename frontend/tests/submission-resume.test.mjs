import test from 'node:test';
import assert from 'node:assert/strict';
import {webcrypto} from 'node:crypto';
import {File} from 'node:buffer';
import {readFileSync} from 'node:fs';
import vm from 'node:vm';
import {setupSubmission} from '../public/submission.js';

const workerSource = readFileSync(new URL('../public/file-hash-worker.js', import.meta.url), 'utf8');
class Worker {
  constructor() {
    const self = {postMessage:data => { if (!this.closed) this.onmessage?.({data}); }};
    vm.runInNewContext(workerSource, {self, crypto:webcrypto, Uint8Array});
    this.handler = self.onmessage;
  }
  postMessage(data) { this.handler({data}).catch(error => this.onerror?.(error)); }
  terminate() { this.closed = true; }
}
globalThis.Worker = Worker;

function page(options) {
  const nodes = new Map();
  const $ = id => {
    if (!nodes.has(id)) nodes.set(id, {
      value:'', textContent:'', hidden:false, disabled:false, duration:5,
      pause(){}, load(){}, removeAttribute(){}, reset(){}
    });
    return nodes.get(id);
  };
  globalThis.document = {getElementById:$};
  const view = setupSubmission(options);
  return {
    $, view,
    async choose(file, valid=true) {
      $('post-file').onchange({target:{files:[file]}});
      $('post-preview').onloadedmetadata?.();
      if (valid) await until(() => !$('post-send').disabled);
      else await until(() => $('post-status').textContent.includes('内容与原投稿不一致'));
    },
    send:() => $('post-form').onsubmit({preventDefault(){}})
  };
}

async function until(check) {
  for (let i=0;i<100;i++) {
    if (check()) return;
    await new Promise(resolve => setTimeout(resolve,5));
  }
  assert.fail('页面状态未达到预期');
}

function storage() {
  const values = new Map();
  globalThis.sessionStorage = {
    getItem:key => values.get(key) ?? null,
    setItem:(key,value) => values.set(key,value),
    removeItem:key => values.delete(key)
  };
  return values;
}

// 真实SHA-256、实际分片调度与多次页面重建共同验证，传输层用假XHR控制失败点。
test('refresh resumes only missing parts and preserves an unconfirmed submission', async () => {
  const values = storage();
  const parts = new Map(), requests = [], sent = [], submissions = [];
  let owner='7', failPart=true, failSubmit=true, accepted=0;
  globalThis.XMLHttpRequest = class {
    upload={};
    open(method,url) { assert.equal(method,'PUT'); this.number=Number(url.split('/').at(-1)); }
    setRequestHeader() {}
    abort() { this.onabort?.(); this.onloadend?.(); }
    getResponseHeader() { return 'tag'+this.number; }
    async send(blob) {
      sent.push(this.number);
      assert.equal(await blob.text(), ['abcd','efgh','ijkl'][this.number-1]);
      if (this.number===2 && failPart) this.status=503;
      else { this.status=200; parts.set(this.number,{etag:'tag'+this.number,sizeBytes:blob.size}); }
      this.onload();
      this.onloadend?.();
    }
  };
  const options={
    ownerId:()=>owner, token:async()=>'csrf', login(){}, authError(){},
    async createTask(body) {
      requests.push(body);
      return {taskId:'42',status:'UPLOADING',upload:{mode:'MULTIPART',partSizeBytes:4}};
    },
    multipart:{
      async parts() { return {completed:false,parts:[...parts].map(([partNumber,value])=>({partNumber,...value}))}; },
      async sign(id,numbers) { return {items:numbers.map(partNumber=>({partNumber,url:'http://storage/'+partNumber,headers:{}}))}; },
      async complete(id,manifest) { assert.deepEqual(manifest.map(p=>p.partNumber),[1,2,3]); }
    },
    async submitTask(id,caption) {
      submissions.push([id,caption]);
      if(failSubmit) throw new Error('response lost');
    },
    accepted(){accepted++;}
  };
  const file = new File(['abcdefghijkl'],'same.mp4');
  let current=page(options);
  current.$('post-caption').value='文案';
  await current.choose(file);
  // Current UI starts upload on selection. Wait for that initial failure
  // instead of clicking Submit, which also attempts an immediate retry.
  await until(() => current.$('post-status').textContent.includes('可重试'));
  assert.deepEqual(sent,[1,2,3]);
  const first=JSON.parse(values.get('vibestream:submission:v1:7'));
  assert.equal(first.sha256,Buffer.from(await webcrypto.subtle.digest('SHA-256',await file.arrayBuffer())).toString('hex'));
  assert.equal(first.taskId,'42');
  assert.equal(Object.keys(first).some(key=>/token|url|header/i.test(key)),false);

  // 新账号不能读取旧账号恢复信息，再切回后保留该账号自己的任务。
  owner='8'; current.view.authChanged();
  assert.equal(current.$('post-resume').textContent,'');
  assert.equal(current.$('post-caption').value,'');
  owner='7'; current.view.authChanged();
  assert.match(current.$('post-resume').textContent,/same.mp4/);

  current=page(options);
  assert.equal(current.$('post-caption').value,'文案');
  await current.choose(new File(['xxxxxxxxxxxx'],'same.mp4'),false);
  assert.equal(current.$('post-send').disabled,true);
  assert.equal(requests.length,1);
  failPart=false;
  await current.choose(file);
  await current.send();
  assert.deepEqual(sent,[1,2,3,2]);
  assert.equal(requests[0].requestId,requests[1].requestId);
  const pending=JSON.parse(values.get('vibestream:submission:v1:7'));
  assert.equal(pending.uploaded,true);
  assert.equal(pending.caption,'文案');

  current=page(options);
  assert.equal(current.$('post-caption').value,'文案');
  await current.choose(file);
  failSubmit=false;
  await current.send();
  assert.equal(requests.length,2);
  assert.deepEqual(submissions,[['42','文案'],['42','文案']]);
  assert.equal(accepted,1);
  assert.equal(values.has('vibestream:submission:v1:7'),false);
});

test('storage unavailability still permits submission', async () => {
  storage();
  globalThis.sessionStorage={getItem(){throw Error('blocked');},setItem(){throw Error('blocked');},removeItem(){throw Error('blocked');}};
  globalThis.XMLHttpRequest=class {
    upload={}; open(){} setRequestHeader(){} getResponseHeader(){return 'etag';}
    abort(){this.onabort?.();this.onloadend?.();}
    send(){this.status=200;this.onload();this.onloadend?.();}
  };
  let accepted=0;
  const current=page({ownerId:()=> '7',login(){},authError(){},token:async()=>'csrf',
    createTask:async()=>({taskId:'42',status:'UPLOADING',upload:{mode:'SINGLE',url:'http://storage',headers:{}}}),
    submitTask:async()=>{},accepted(){accepted++;}});
  current.$('post-caption').value='文案';
  await current.choose(new File(['abcd'],'small.mp4'));
  await current.send();
  assert.equal(accepted,1);
  assert.equal(current.$('post-send').disabled,true);
});


test('clear removes only the current account draft', async () => {
  const values=storage();
  const draft={owner:'7',requestId:'550e8400-e29b-41d4-a716-446655440000',taskId:'42',
    fileName:'a.mp4',sizeBytes:4,sha256:'a'.repeat(64),caption:'文案',submittedCaption:null,uploaded:false};
  values.set('vibestream:submission:v1:7',JSON.stringify(draft));
  values.set('vibestream:submission:v1:8','other-account');
  const current=page({ownerId:()=> '7'});
  assert.match(current.$('post-resume').textContent,/a.mp4/);
  current.$('post-clear').onclick();
  assert.equal(values.has('vibestream:submission:v1:7'),false);
  assert.equal(values.get('vibestream:submission:v1:8'),'other-account');
  assert.equal(current.$('post-resume').textContent,'');
});
