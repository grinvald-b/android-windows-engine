# What shells do with children of their own: each line must come out as on Linux.
# (Several may run at once: each has a folder of its own.)
cd /data; mine=fork.$$; mkdir $mine; cd $mine
x=before
echo mine > fork.txt; cat fork.txt; ls fork.txt
(x=inside; cd /system; echo "$x $PWD"; exit 3); echo "$? $x ${PWD%.*}"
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
# Those that go on beside each other.
{ sleep 0.3; echo later; } & echo first; wait
i=0; while [ $i -lt 3000 ]; do echo $i; i=$((i + 1)); done | while read a; do echo $((a + 1)); done | (n=0; while read a; do n=$((n + a)); done; echo "the sum is $n")
# (Before a child runs its first command it forgets signals that came, on Linux too.)
# (And a shell that SIGTERM ends sends it to its whole group, if the shell is the first of one.  So the group
# must be known here, however these lines are run: one that is not of this shell, then one that is.)
echo '(echo > busy.txt; while :; do :; done) & busy=$!; while [ ! -s busy.txt ]; do :; done; kill $busy; wait $busy; echo "a busy one ended with $?"' > busy.sh
(sh busy.sh; echo $?); rm busy.txt; (setsid -w sh busy.sh; echo "and its group with $?")
(sleep 5; echo never) & kill -9 $!; wait $!; echo "and one that waits with $?"
sh -c '(sleep 0.3; echo "after the end of its parent") &' | cat
trap 'echo bye' EXIT
(trap 'echo child' EXIT; echo leaves)
/system/bin/no-such-program 2> /dev/null; echo $?
# Open files beyond the first three go to a program that is started: files, a folder, and pipes both ways.
sh -c 'cat <&3; echo more >&4' 3< fork.txt 4> four.txt; cat four.txt; rm four.txt
echo 'through a pipe' | sh -c 'cat <&5' 5<&0 < /dev/null
sh -c 'echo "into a pipe" >&6' 6>&1 > /dev/null | cat
{ sh -c 'sleep 0.3; echo "and its end is heard" >&7' 7>&1 > /dev/null; } | { cat; echo end; }
rm fork.txt busy.txt busy.sh; [ -e fork.txt ] || echo gone
cd ..; rmdir $mine; [ -e $mine ] || echo "its folder too"
