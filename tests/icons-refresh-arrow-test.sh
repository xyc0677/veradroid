#!/bin/sh
# #592 / #678（同一位用户报了两次）：下拉面板“清残影”“重启安卓”图标的圆弧箭头是反的——弧从箭头那一端往顺时针画，
# 箭头尖也朝顺时针，等于箭头顶着弧身往里指。#592 那次只把重启和旋转两个图标区分开，没动箭头。
# 这里从 Icons.java 里取出弧的角度和箭头三点，算一遍：箭头在弧的终点，尖顺着弧的走向（顺时针切线，夹角 < 25°），
# 两翼都在尖的后面，尖落在缺口里（不压在弧身上）。REFRESH 和 RESTART 两个图标的弧和箭头相同。
cd "$(dirname "$0")/.." || exit 2
I=android/packages/VeraHome/src/com/veradroid/home/Icons.java
fail=0
F() { echo "FAIL: $*"; fail=1; }
for k in REFRESH RESTART; do
    blk=$(sed -n "/^        case $k: {/,/break; }/p" $I)
    arc=$(echo "$blk" | sed -n 's/.*drawArc(new RectF(\([0-9.f, ]*\)), *\(-\{0,1\}[0-9.]*\), *\([0-9.]*\), false, p);.*/\1 \2 \3/p' | tr -d 'f,')
    pol=$(echo "$blk" | sed -n 's/.*poly(c, p, \([0-9.f, ]*\));.*/\1/p' | tr -d 'f,')
    [ -n "$arc" ] && [ -n "$pol" ] || { F "$k: cannot read the arc / arrow from Icons.java"; continue; }
    out=$(echo "$arc $pol" | awk '{
        l=$1; t=$2; r=$3; b=$4; a0=$5; sw=$6; x1=$7; y1=$8; tx=$9; ty=$10; x2=$11; y2=$12
        pi=3.14159265358979; cx=(l+r)/2; cy=(t+b)/2; R=(r-l)/2
        ae=(a0+sw)*pi/180; ex=cx+R*cos(ae); ey=cy+R*sin(ae)          # 弧的终点（Android：0° 在 3 点钟，顺时针为正）
        dx=-sin(ae); dy=cos(ae)                                        # 终点处顺时针方向的切线
        mx=(x1+x2)/2; my=(y1+y2)/2; ax=tx-mx; ay=ty-my; al=sqrt(ax*ax+ay*ay)   # 箭头的朝向：两翼中点 -> 尖
        dot=(ax*dx+ay*dy)/al; ang=atan2(sqrt(1-dot*dot), dot)*180/pi
        dist=sqrt((tx-ex)^2+(ty-ey)^2)                                 # 尖离弧终点多远
        w1=((x1-tx)*dx+(y1-ty)*dy); w2=((x2-tx)*dx+(y2-ty)*dy)         # 两翼在尖的前面（>0）还是后面（<0）
        at=atan2(ty-cy, tx-cx)*180/pi; if (at<0) at+=360                # 尖所在的角度：应当在缺口里
        gap0=(a0+sw)%360; gapok=0; d=at-gap0; if (d<0) d+=360; if (d < 360-sw) gapok=1
        printf "ang=%.0f dist=%.2f w1=%.2f w2=%.2f gapok=%d sweep=%d\n", ang, dist, w1, w2, gapok, sw
    }')
    echo "$k: $out"
    set -- $(echo "$out" | tr '=' ' ')
    ang=$2; dist=$4; w1=$6; w2=$8; gapok=${10}
    [ "${ang%.*}" -lt 25 ] || F "$k: arrow points ${ang}° away from the direction the arc runs"
    awk -v d="$dist" 'BEGIN { exit !(d < 2.0) }' || F "$k: arrow tip is $dist away from the end of the arc"
    awk -v a="$w1" -v b="$w2" 'BEGIN { exit !(a < 0 && b < 0) }' || F "$k: both barbs must be behind the tip ($w1, $w2)"
    [ "$gapok" = 1 ] || F "$k: arrow tip sits on the arc, not in the gap"
done
a=$(sed -n '/^        case REFRESH: {/,/break; }/p' $I | grep -c 'drawArc\|poly'); b=$(sed -n '/^        case RESTART: {/,/break; }/p' $I | grep 'drawArc\|poly' | sort -u | wc -l | tr -d ' ')
[ "$(sed -n '/^        case REFRESH: {/,/break; }/p' $I | grep 'drawArc\|poly')" = "$(sed -n '/^        case RESTART: {/,/break; }/p' $I | grep 'drawArc\|poly')" ] || F "REFRESH and RESTART must share the same arc and arrow"
[ $fail = 0 ] && echo "icons-refresh-arrow: ok" || { echo "icons-refresh-arrow: FAIL"; exit 1; }
