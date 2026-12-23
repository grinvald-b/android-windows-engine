# What shells do with children of their own: each line must come out as on Linux.
cd /data
x=before
echo mine > fork.txt; cat fork.txt; ls fork.txt
(x=inside; cd /system; echo "$x $PWD"; exit 3); echo "$? $x $PWD"
y=$(echo one; x=other; echo two); echo "$y $x"
echo "$(echo "deep $(echo deeper; (echo deepest))")"
echo 'שלום world' | cat | tr a-z A-Z
printf '3\n1\n2\n' | sort | while read n; do echo "got $n"; done
i=0; while [ $i -lt 20 ]; do i=$((i + 1)); v=$(cat fork.txt); done; echo "$i $v"
big=$(i=0; while [ $i -lt 3000 ]; do echo "line $i of what a child writes to its parent"; i=$((i + 1)); done); echo ${#big}
false | true; echo $?; true | false; echo $?
f() { echo "a function $1"; return 4; }
f here | cat; z=$(f there); echo "$? $z"
(sh -c 'exit 7'; echo $?; false); echo $?
cat fork.txt & wait $!; echo "waited $?"
trap 'echo bye' EXIT
(trap 'echo child' EXIT; echo leaves)
/system/bin/no-such-program 2> /dev/null; echo $?
rm fork.txt; [ -e fork.txt ] || echo gone
