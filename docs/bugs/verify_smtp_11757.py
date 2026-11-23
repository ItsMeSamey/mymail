#!/usr/bin/env python3
"""Run real SMTP parser sources in a small JVM, independently of the Android build."""
from pathlib import Path
import os, re, subprocess, sys, json
root=Path(__file__).resolve().parents[2]
work=root/'build/verification/smtp-11757'
work.mkdir(parents=True,exist_ok=True)
src=next((root/'mail/protocols/smtp/src/main').rglob('SmtpResponseParser.kt')).parent
package=re.search(r'^package (.+)$',(src/'SmtpResponseParser.kt').read_text(),re.M)[1]
peek=next((root/'mail/common').rglob('PeekableInputStream.kt'))
peek_package=re.search(r'^package (.+)$',peek.read_text(),re.M)[1]
compiler=next((root/'build/termux/gradle-home/wrapper/dists').rglob('kotlin-compiler-embeddable-*.jar'))
lib=compiler.parent
stdlib=next(lib.glob('kotlin-stdlib-*.jar'))
okio=next((root/'build/termux/gradle-home/caches').rglob('okio-jvm-*.jar'))
annotations=next((root/'build/termux/gradle-home/caches/modules-2/files-2.1/org.jetbrains/annotations').rglob('*.jar'))
java='/data/data/com.termux/files/usr/lib/jvm/java-25-openjdk/bin/java'
cases=[
 ('trailing single space',['AUTH PLAIN LOGIN '],{'AUTH':['PLAIN','LOGIN']}),
 ('trailing multiple spaces',['AUTH PLAIN LOGIN   '],{'AUTH':['PLAIN','LOGIN']}),
 ('vendor legacy AUTH plus standard AUTH',['AUTH=LOGIN PLAIN','AUTH PLAIN LOGIN XOAUTH2 '],{'AUTH':['PLAIN','LOGIN','XOAUTH2']}),
 ('normal AUTH',['AUTH PLAIN LOGIN'],{'AUTH':['PLAIN','LOGIN']}),
 ('duplicate AUTH keeps first',['AUTH PLAIN ','AUTH LOGIN'],{'AUTH':['PLAIN']}),
 ('valid surrounding extensions',['PIPELINING','AUTH PLAIN LOGIN ','8BITMIME','SIZE 100'],{'PIPELINING':[],'AUTH':['PLAIN','LOGIN'],'8BITMIME':[],'SIZE':['100']}),
 ('parameterless capability padding',['8BITMIME '],{'8BITMIME':[]}),
 ('AUTH without mechanisms',['AUTH '],{'AUTH':[]}),
 ('interior empty parameter',['AUTH PLAIN  LOGIN'],{}),
 ('tab inside parameter',['AUTH PLAIN\tLOGIN'],{}),
 ('tab at end',['AUTH PLAIN\t'],{}),
 ('leading space',[' AUTH PLAIN'],{}),
 ('space-only line',['   '],{}),
 ('invalid keyword',['AUTH=PLAIN '],{}),
 ('mechanism boundaries',['AUTH PLAIN-CLIENTTOKEN '],{'AUTH':['PLAIN-CLIENTTOKEN']}),
 ('SIZE padding',['SIZE 104857600 '],{'SIZE':['104857600']}),
]
def ks(s):return json.dumps(s,ensure_ascii=True)
rows=[]
for name,lines,expected in cases:
 text='250-smtp.example\r\n'+''.join(('250 ' if i==len(lines)-1 else '250-')+line+'\r\n' for i,line in enumerate(lines))
 entries=', '.join(ks(k)+' to listOf<String>('+', '.join(ks(x) for x in v)+')' for k,v in expected.items())
 rows.append('Case('+ks(name)+', '+ks(text)+', mapOf<String, List<String>>('+entries+'))')
harness=work/'Smtp11757Harness.kt'
harness.write_text('package '+package+'\nimport '+peek_package+'.PeekableInputStream\n'+'''
private data class Case(val name: String, val wire: String, val expected: Map<String,List<String>>)
fun main() {
 val cases=listOf(
'''+',\n'.join(rows)+'''
 )
 var failures=0
 val logger=object:SmtpLogger {
  override val isRawProtocolLoggingEnabled=false
  override fun log(throwable:Throwable?,message:String,vararg args:Any?) {}
 }
 for(case in cases) {
  try {
   val input=PeekableInputStream(case.wire.byteInputStream())
   val result=SmtpResponseParser(logger,input).readHelloResponse() as SmtpHelloResponse.Hello
   check(result.keywords==case.expected) { "expected "+case.expected+", got "+result.keywords }
   check(input.read()==-1) { "response not fully consumed" }
   check(result.response.texts.last()==case.wire.trimEnd('\\r','\\n').substringAfterLast("\\r\\n").drop(4)) {
    "original response text changed"
   }
   println("PASS "+case.name)
  } catch(e:Throwable) { failures++; println("FAIL "+case.name+": "+e.javaClass.simpleName+": "+e.message) }
 }
 println((cases.size-failures).toString()+"/"+cases.size+" parser checks passed")
 if(failures>0) kotlin.system.exitProcess(1)
}
''')
sources=[str(src/(n+'.kt')) for n in ['SmtpResponseParser','SmtpHelloResponse','SmtpResponse','SmtpLogger','SmtpResponseParserException','EnhancedStatusCode','StatusCodeClass']]
classes=work/'classes'
classes.mkdir(exist_ok=True)
classpath=os.pathsep.join(map(str,[stdlib,okio,annotations]))
cmd=[java,'-Xmx256m','-cp',str(lib/'*'),'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-classpath',classpath,'-d',str(classes),*sources,str(peek),str(harness)]
print('Compiling actual production parser sources with',compiler.name,'and',okio.name,flush=True)
subprocess.run(cmd,check=True)
sys.exit(subprocess.run([java,'-Xmx128m','-cp',os.pathsep.join([str(classes),classpath]),package+'.Smtp11757HarnessKt']).returncode)
