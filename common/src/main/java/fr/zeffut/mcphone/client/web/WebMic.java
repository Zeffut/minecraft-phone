package fr.zeffut.mcphone.client.web;

import fr.zeffut.mcphone.client.net.VoiceIO;

import java.util.Base64;

/**
 * Micro des pages web = micro du téléphone (celui choisi dans Réglages, indépendant de Simple Voice Chat).
 *
 * Chromium n'ouvre jamais lui-même de micro : la page reçoit un getUserMedia() remplacé (script {@link #JS},
 * injecté dans chaque document) qui renvoie une piste audio fabriquée dans la page, alimentée trame par trame
 * (PCM 24 kHz, 40 ms) par la capture du téléphone. La page prévient Java par la console quand elle ouvre ou
 * ferme sa dernière piste ; le micro est aussi coupé quand la page change ou que l'app passe en arrière-plan.
 */
final class WebMic {
    /** Messages console de la page vers Java. */
    static final String SIGNAL = "__mcphone_mic:";

    private final WebView view;
    private VoiceIO io;

    WebMic(WebView view) { this.view = view; }

    boolean active() { return io != null; }

    synchronized void start() {
        fr.zeffut.mcphone.PhoneMod.LOG.info("Micro web : ouvert par la page");
        if (io != null) return;
        VoiceIO v = new VoiceIO();
        io = v;
        v.capture(pcm -> {
            if (io != v) return;
            byte[] b = new byte[pcm.length * 2];
            for (int i = 0; i < pcm.length; i++) { b[2 * i] = (byte) pcm[i]; b[2 * i + 1] = (byte) (pcm[i] >> 8); }
            view.run("window.__mcpMic&&__mcpMic('" + Base64.getEncoder().encodeToString(b) + "')");
        });
    }

    synchronized void stop() {
        if (io == null) return;
        fr.zeffut.mcphone.PhoneMod.LOG.info("Micro web : fermé");
        io.stop();
        io = null;
    }

    /** Coupe le micro et prévient la page (ses pistes se terminent). */
    void release() {
        if (io == null) return;
        stop();
        view.run("window.__mcpMicEnd&&__mcpMicEnd()");
    }

    String error() { VoiceIO v = io; return v == null ? null : v.micError(); }

    /** Script injecté dans chaque page (une fois par document). */
    static final String JS = """
        (()=>{const md=navigator.mediaDevices;if(!md||window.__mcpMic)return;
        const R=24000,LABEL='Phone microphone';let q=[],qn=0,pos=0,ctx=null,dst=null,live=new Set();
        window.__mcpMic=b=>{const s=atob(b),n=s.length>>1,a=new Float32Array(n);
          for(let i=0;i<n;i++){let v=s.charCodeAt(2*i)|(s.charCodeAt(2*i+1)<<8);if(v>32767)v-=65536;a[i]=v/32768;}
          q.push(a);qn+=n;while(qn>R/2&&q.length>1){qn-=q.shift().length;pos=0;}};
        const sig=m=>console.debug('__mcphone_mic:'+m);
        const end=t=>{if(!live.delete(t))return;if(!live.size){sig('stop');q=[];qn=0;pos=0;}};
        window.__mcpMicEnd=()=>{for(const t of [...live]){try{t.__mcpStop()}catch(e){}t.dispatchEvent(new Event('ended'));end(t);}};
        function graph(){if(ctx)return;ctx=new AudioContext();dst=ctx.createMediaStreamDestination();
          const p=ctx.createScriptProcessor(1024,1,1),step=R/ctx.sampleRate,g=ctx.createGain();g.gain.value=0;
          p.onaudioprocess=e=>{const o=e.outputBuffer.getChannelData(0);for(let i=0;i<o.length;i++){
            while(q.length&&pos>=q[0].length){pos-=q[0].length;qn-=q[0].length;q.shift();}
            if(q.length){o[i]=q[0][pos|0];pos+=step;}else o[i]=0;}};
          p.connect(dst);p.connect(g);g.connect(ctx.destination);}
        const deny=(n,m)=>new DOMException(m,n);
        md.getUserMedia=async function(c){c=c||{};
          if(c.video)throw deny('NotFoundError','Requested device not found');
          if(!c.audio)throw new TypeError('audio or video required');
          graph();try{await ctx.resume()}catch(e){}
          const t=dst.stream.getAudioTracks()[0].clone();t.__mcpStop=t.stop.bind(t);
          t.stop=function(){t.__mcpStop();end(t);};t.addEventListener('ended',()=>end(t));
          try{Object.defineProperty(t,'label',{value:LABEL})}catch(e){}
          if(!live.size)sig('start');live.add(t);return new MediaStream([t]);};
        const legacy=(c,ok,ko)=>md.getUserMedia(c).then(ok,ko);
        navigator.getUserMedia=navigator.webkitGetUserMedia=legacy;
        const en=md.enumerateDevices&&md.enumerateDevices.bind(md);
        md.enumerateDevices=async function(){let l=[];try{l=en?await en():[]}catch(e){}
          l=l.filter(d=>d.kind!=='audioinput');const d={deviceId:'default',kind:'audioinput',label:LABEL,groupId:'mcphone'};
          d.toJSON=()=>({deviceId:d.deviceId,kind:d.kind,label:d.label,groupId:d.groupId});return [d,...l];};
        const pm=navigator.permissions;if(pm&&pm.query){const pq=pm.query.bind(pm);
          pm.query=function(x){if(x&&(x.name==='microphone'||x.name==='audio_capture')){const s=new EventTarget();
            s.state='granted';s.name=x.name;s.onchange=null;return Promise.resolve(s);}return pq(x);};}
        })();""";
}
