// Local preview only. The JVM exits cleanly when the supervisor releases its input pipe.
import {spawn} from 'node:child_process'
import {openSync,existsSync,writeFileSync,unlinkSync} from 'node:fs'
import {resolve} from 'node:path'
process.chdir(resolve(import.meta.dirname, '..'))
const file='.demo/stop-'+process.pid
const out=openSync('.demo/service.log','a')
const jvm=spawn('.tools/runtime/bin/java.exe', ['-Dhouse.stdio=true','-Dserver.port=19280','-Dhouse.dir=.demo/data','-jar','.demo/demo.jar'], {windowsHide:true,stdio:['pipe',out,out]})
const state='.demo/preview-'+process.pid+'.pid'
writeFileSync(state,String(jvm.pid))
const watch=setInterval(()=>{
  if(!existsSync(file))return
  unlinkSync(file)
  clearInterval(watch)
  jvm.stdin.end('STOP\n')
},450)
jvm.once('exit',()=>{clearInterval(watch);if(existsSync(state))unlinkSync(state)})
