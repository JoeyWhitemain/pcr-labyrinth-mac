#!/bin/zsh
# Stop only. No ADB, account access, relaunch or continuation.
set -eu
dir="$HOME/Library/Application Support/DawnLabyrinth/Control"
sent=0
for file in "$dir"/run-*.ready(N.); do
    if /bin/mv -n "$file" "$file.hold"; then
        sent=1
        for n in {1..100}; do
            [[ -e "$file.hold" ]] || break
            /bin/sleep 0.1
        done
        if [[ -e "$file.hold" ]]; then
            print "未收到引擎确认，可能是旧记录。请查看助手状态。"
        else
            print "引擎已响应。是否保局请查看助手，恢复时请点「核验续跑」。"
        fi
    fi
done
if (( ! sent )); then
    print "未找到可接收请求的新版协议任务。请检查助手窗口。"
fi
