import Foundation

extension Screen {
    // The selected portrait has a yellow tick over a dark veil.
    func tick(_ x:Int,_ y:Int)->Bool {
        var yellow=0
        for dy in -14...13 {
            for dx in -14...13 {
                let (r,g,b)=rgb(x+dx,y+dy)
                if r>225 && g>167 && g<245 && b<120 {yellow+=1}
            }
        }
        return yellow>114
    }
    func available(_ x:Int,_ y:Int)->Bool {
        // Occupied cards on other teams are shaded but have no tick.
        var lit=0
        for dy in stride(from:-30,through:20,by:5){
            for dx in stride(from:-36,through:36,by:5){
                let (r,g,b)=rgb(x+dx,y+dy)
                if max(r,g,b)>190 {lit+=1}
            }
        }
        return lit>=15
    }
    func portrait(_ x:Int,_ y:Int)->Bool {
        var count=0
        for dx in stride(from:-38,through:38,by:6) {
            for dy in stride(from:-38,through:38,by:6) {
                let (r,g,b)=rgb(x+dx,y+dy)
                if max(r,g,b)-min(r,g,b)>32 && max(r,g,b)>145 {count+=1}
            }
        }
        return count>26
    }
    func glow(_ x:Int,_ y:Int)->Int {
        var n=0
        for dy in stride(from:-44,through:44,by:3) {
            for dx in stride(from:-57,through:57,by:3) {
                let (r,g,b)=rgb(x+dx,y+dy)
                if b>220 && g>178 && b-r>64 {n+=1}
            }
        }
        return n
    }
    var node:Action? {
        // The camera centres the reachable column. Pick the strongest cyan platform.
        var best=128, row=0
        for y in stride(from:125,through:475,by:5) {
            let n=glow(480,y)
            if n>best {row=y;best=n}
        }
        if row>0 {return Action("前往发光节点",[480,row-25])}
        // The boss name is already visible behind a locked, unreached shop.
        if let boss=find("首领",150...470,420...795) {
            return Action("选择首领格",[boss.x,boss.y-54])
        }
        return nil
    }
}

struct Battle {
    var shop=Shop()
    var running=false
    var retries=0
    var roster=[Int]()
    var assigned=[String:Set<Int>]()
    var previous=[String:Set<Int>]()
    var lineup=[Card]()
    var removeSlots=0
    var rearranging=false
    var awaitingRetry=false
    var steps=0
    var team=""

    mutating func decide(_ s:Screen)->Action {
        if s.has("移动目标确认"),s.has("移动到"),let ok=s.find("确认",365...445,530...650),s.blue(ok.x-48,ok.y) {
            return tap("确认移动",ok,2.4)
        }
        if s.has("无法获得报酬"),let ok=s.find("确认",365...445,408...552),!s.has("取消"){
            return tap("关闭无报酬提示",ok)
        }
        if let action=shop.decide(s) {return action}
        if s.has("队伍编组") && s.has("总战力") {
            return formation(s)
        }
        if s.has("查看地图") && (s.has("战斗格") || s.has("首领") || s.has("报酬")),
           let go=s.find("挑战",447...530,734...910),s.blue(go.x-50,go.y) {
            team="";roster=[];lineup=[]
            return tap("进入战斗编组",go)
        }
        if s.has("伤害报告") || s.has("斗失败") || s.has("战斗结果") || s.has("胜利") || s.has("阿尔法强化吧") || s.has("获得道具") || s.has("WIN") || running {
            if let next=s.find("下一步",495...589,730...898),s.blue(next.x-47,next.y) {
                running=false
                return tap("查看战斗结果",next,1.6)
            }
            if let retry=s.find("重新挑战",500...585,735...896),s.has("斗失败") || s.has("伤害报告") {
                if awaitingRetry {return wait("等待重新挑战")}
                guard retries<1 else {return pause("换阵重试仍战败，保留本局，通关数不变")}
                retries+=1;running=false;previous=assigned;assigned=[:];rearranging=true;team="";awaitingRetry=true
                return tap("战败，换阵重试一次",retry,2)
            }
        }
        let event=s.has("触发事件") || s.has("触发了")
        let reward=["角色加入奖励","成为伙伴","获得道具的机会","请选择要获得","还剩"].contains(where:s.has)
        if event || reward {
            let choices=s.words.filter{$0.text.contains("选择") && $0.text.count<5 && (388...545).contains($0.y)}
            if let choice=event ? choices.sorted(by:{$0.x<$1.x}).first:s.rewardChoice(choices) {
                return tap(event ? "选择事件选项":"选取角色或遗物",choice,1.8)
            }
        }
        if s.mapVisible,let node=s.node {
            running=false;retries=0;awaitingRetry=false;rearranging=false;assigned=[:];previous=[:];team=""
            return node
        }
        // A three-party boss can take several minutes. Allow handoff while it is in progress.
        if s.find("立即",386...480) != nil || s.find("自动",432...502,867...946) != nil || s.has("连结爆发") {
            running=true
        }
        if running || s.has("AUTO") {return wait("等待自动战斗",180)}
        return wait("等待局内画面",8)
    }
    mutating func formation(_ s:Screen)->Action {
        guard let go=s.find("战斗开始",438...551,763...920) ?? s.find("队伍",442...541,790...915) else{return wait("等待编组按钮")}
        let boss=s.find("队伍",85...140,50...370) != nil
        let marker=boss ? (go.text.contains("2") ? "队伍1":go.text.contains("3") ? "队伍2":"队伍3"):"普通"
        awaitingRetry=false
        let slots=[96,206,315,425,534].filter{s.portrait($0,go.y)}
        let filled=slots.count
        if marker != team {
            team=marker;roster=[];lineup=[];steps=0
            removeSlots=rearranging ? filled:0
        }
        guard steps<19 else{return pause("请检查队伍编组")}
        if removeSlots>0,let x=slots.first {
            removeSlots-=1;steps+=1
            return Action("调整"+marker+" · 清空旧队员 \(removeSlots)",[x,go.y],0.6)
        }
        let y0=boss ? 265:200
        if filled<5 {
            let candidates=(0..<16).compactMap{ i -> Card? in
                let x=110+Int((Double(i%8)*105.5).rounded()),y=y0+i/8*110
                guard !roster.contains(i),s.portrait(x,y),!s.tick(x+34,y-20),s.available(x,y) else{return nil}
                return Card(index:i,role:s.identify(x,y))
            }
            if lineup.isEmpty {
                lineup=bestTeam(candidates,boss:boss,variant:retries,exclude:previous[marker] ?? [])
            }
            if let card=lineup.first(where:{c in candidates.contains{$0.index==c.index}}) ?? candidates.max(by:{($0.role?.strength ?? 0)<($1.role?.strength ?? 0)}) {
                let i=card.index
                roster.append(i);assigned[marker,default:[]].insert(i);steps+=1
                return Action("编组 · "+marker+" · "+(card.role?.name ?? "候补 \(i+1)"),[card.x,y0+i/8*110],0.65)
            }
        }
        guard (filled>0 || boss) && (s.blue(899,go.y) || s.blue(801,go.y)) else {return wait("请检查编组和角色列表")}
        if go.text.contains("队伍") {return tap("切换至"+go.text,go)}
        running=true;rearranging=false
        return tap("战斗开始 · 当前队伍 \(filled) 人",go,3)
    }
}
