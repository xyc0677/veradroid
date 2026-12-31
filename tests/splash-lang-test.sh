#!/bin/bash
# 开机画面底部进度框里的字：VD_LANG=en / ja 时阶段名、已用时间、正在优化哪个应用、慢的提示都不能夹中文，也不能宽出框；
# zh 和没设语言时和原来一样是中文。$W/splash.dexopt 必须一直是中文（bw_dexn 从里面取序号判断有没有进展）。
# 有 busybox 就用它的 sh 跑（Kindle 上是 BusyBox ash）。三条线并行。
cd "$(dirname "$0")/.." || exit 1
SHB=sh; command -v busybox >/dev/null 2>&1 && busybox sh -c : 2>/dev/null && SHB="busybox sh"
echo "用 $SHB"
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
one() { # 线
    h=$1; D=$T/$h; L=host/$h/boot/lib; mkdir -p $D/w $D/x/ctl $D/vd $D/sys; echo 9.9.9 > $D/vd/version; echo 9.9.9 > $D/sys/booted.version
    { sed -n '/^vp_mmss()/p' $L/progress.sh; for f in sp_stage sp_info_tr sp_info sp_escape_hint sp_draw; do sed -n "/^$f() {/,/^}/p" $L/splash.sh; done
      cat <<'X'
[ "$LG" = auto ] || vd_lang() { echo "$LG"; }
date() { echo 1000000; }     # 固定时钟：几种语言先后跑，跨过一秒“已用”就会差 1
vp_sc() { echo $1; }; sp_geom() { SPTX=0; SPTW=852; SPPX=0; SPPW=0; SPY=0; SPI1=204; SPI2=258; SPM=0; SPW=0; SPH=0; G_BARW=1072; VP_N=20; }
vp_cell() { :; }; vp_bar_all() { :; }; vp_ref() { :; }; vp_t() { [ "$9" = 1 ] || printf '%s\t%s\t%s\n' "$3" "$5" "${10}"; }
say() { rm -f $W/splash.txt $W/splash.dexopt $X/ctl/compile.status; [ -z "$3" ] || echo "$3" > $W/splash.dexopt; [ -z "$4" ] || printf 'state=running\nindex=12\ntotal=34\npkg=%s\n' "$4" > $X/ctl/compile.status
        touch $W/splash.on; echo 0 > $W/splash.cells; echo $(( $(date +%s) - $2 )) > $W/splash.t0; sp_draw 50 "$1" norefresh; }
P=com.example.averyveryverylong.packagename.reader
while IFS= read -r s; do say "$s" 5; done < $STAGES
echo 9.9.8 > $SYS/booted.version; say 准备桌面 5; echo 9.9.9 > $SYS/booted.version
say 准备桌面 64; say 准备桌面 5 "正在优化应用 第 123 个 · $P"; say 准备桌面 754 "" $P; say 准备桌面 754 "正在优化应用 第 3 个 · com.x"
for g in TL TR BL BR; do G_TL=none G_TR=none G_BL=none G_BR=none; eval G_$g=kindle; say 准备桌面 754; done
X
    } > $D/s.sh
    # 阶段名从代码里取：以后加了新的阶段名、忘了给译文，这里会报
    { sed -n 's/.*TXT="\([^"]*\)".*/\1/p' $L/bootwatch.sh; sed -n 's/.*splash_update [^"]*"[^"]*" "\([^"]*\)".*/\1/p; s/.*splash_update [0-9][0-9]* "\([^"]*\)".*/\1/p' $L/bootwatch.sh; echo 正在准备; echo "正在启动 Android"; } | sort -u > $D/stages
    n=$(grep -c . $D/stages); [ "$n" -ge 12 ] && echo "ok   $h：$n 个阶段名" || echo "FAIL $h：只取到 $n 个阶段名"
    for l in zh auto en ja; do mkdir -p $D/$l/w $D/$l/x/ctl; ( LG=$l W=$D/$l/w X=$D/$l/x VD=$D/vd SYS=$D/$l; export LG W X VD SYS; echo 9.9.9 > $SYS/booted.version; STAGES=$D/stages $SHB $D/s.sh > $D/$l.out 2> $D/$l.err ); [ -s $D/$l.err ] && echo "FAIL $h $l：$(head -n 2 $D/$l.err)"; done
    cmp -s $D/zh.out $D/auto.out && grep -q '第一次开机' $D/zh.out && grep -q '比平常慢一些' $D/zh.out && grep -q '长按屏幕左下角' $D/zh.out && grep -q '	已用 1:0' $D/zh.out && echo "ok   $h：中文 / 没设语言时是中文，两者一样" || echo "FAIL $h：中文界面的字变了"
    python3 -I - $h $D/zh.out $D/en.out $D/ja.out <<'P'
import re,sys
h=sys.argv[1]; R=[[l.rstrip('\n').split('\t') for l in open(p,encoding='utf-8')] for p in sys.argv[2:]]
zh,en,ja=R; bad=[]
if not len(zh)==len(en)==len(ja)>40: bad.append('行数 %s'%[len(r) for r in R])
em=lambda c: .6 if ord(c)<0x2000 else 1.0          # 保守估计：黑体 / 宋体的西文不到 0.6 字宽
def lines(s,w,px,cjk):                              # 贪心折行：英文按词，日文随处可断
    n,x=1,0
    for t in (list(s) if cjk else re.findall(r'\S+\s*',s)):
        k=sum(map(em,t.rstrip() or t))*px
        if x and x+k>w: n+=1; x=0
        x+=sum(map(em,t))*px
        if k>w: n+=1
    return n
for name,rows in (('en',en),('ja',ja)):
    for z,r in zip(zh,rows):
        w,px,s=int(r[0]),int(r[1]),r[2] if len(r)>2 else ''
        src=z[2] if len(z)>2 else ''
        if bool(src)!=bool(s): bad.append(f'{name} 空了：{src}')
        if name=='en' and re.search('[\u3000-\u9fff\uff00-\uffef]',s): bad.append(f'en 夹中文：{s}')
        if name=='ja' and s and (s==src or re.search('[这吗们应优启动进应扫类库备]',s) and not re.search('[ぁ-んァ-ン]',s) or re.search('已用|优化|应用|启动|扫描|准备|长按',s)): bad.append(f'ja 夹中文：{s}')
        # 第二行（px 25，每 5 秒重画时是 26）能放两行，别的只有一行（“已用”那行重画时是 30）
        px2={25:26,28:30}.get(px,px); mx=2 if px==25 else 1
        if lines(s,w,px2,name=='ja')>mx: bad.append(f'{name} 超出 {mx} 行：{s}')
print(*(f'FAIL {h}：{b}' for b in dict.fromkeys(bad)) if bad else [f'ok   {h}：英文 / 日文 {len(en)} 行都翻了，没有宽出框'],sep='\n')
P
    grep -q 'echo "正在优化应用 第 \$dn 个' $L/bootwatch.sh && echo "正在优化应用 第 7 个 · com.x" > $D/w/splash.dexopt && [ "$(W=$D/w X=$D/x $SHB -c "$(grep '^bw_dexn()' $L/bootwatch.sh); bw_dexn")" = 7 ] && echo "ok   $h：splash.dexopt 仍是中文，bw_dexn 取得到序号" || echo "FAIL $h：bw_dexn 取不到序号"
}
for h in pw6 k49 legacy; do one $h > $T/$h.log 2>&1 & done; wait
cat $T/pw6.log $T/k49.log $T/legacy.log
if grep -q '^ok' $T/legacy.log && [ "$(cat $T/*.log | grep -c '^ok')" = 12 ] && ! cat $T/*.log | grep -qv '^ok'; then echo "splash-lang-test: ok"; else echo "splash-lang-test: FAILED"; exit 1; fi
