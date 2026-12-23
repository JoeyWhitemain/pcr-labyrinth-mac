import Foundation

enum Kind {case touch,wait,hold,finish}
struct Action:CustomStringConvertible {
    let kind:Kind, name:String, points:[Int], delay:Double, maxRepeats:Int
    var description:String {"\(name) \(points)"}
    init(_ name:String,_ points:[Int]=[],_ delay:Double=1.05,_ maxRepeats:Int=2,_ kind:Kind = .touch){
        self.name=name;self.points=points;self.delay=delay;self.maxRepeats=maxRepeats;self.kind=kind
    }
}
func wait(_ name:String="等待画面稳定",_ count:Int=6)->Action {Action(name,[],1,count,.wait)}
func pause(_ name:String)->Action {Action(name,[],0,0,.hold)}
func tap(_ name:String,_ w:Word,_ delay:Double=1.05)->Action {Action(name,[w.x,w.y],delay)}

struct Plan {
    var queue=[guilds[2]], difficulty=5, limit=3, goal=0
    var done=0, tries=0
    var guild:String {queue[done]}
    var verified=false, changing=false, shifts=0
    var inRun=false, screening=false, scanned=false, returning=false, wantRefund=false, refundSent=false
    var result=false, resuming=false
    var picked=[Int]()
    var lastCount=0
    var battle=Battle()
    mutating func reset() {
        verified=false;changing=false;shifts=0
        inRun=false;screening=false;scanned=false;returning=false;wantRefund=false;refundSent=false
        result=false;picked=[];lastCount=0
        battle=Battle()
    }
    mutating func decide(_ s:Screen)->Action {
        if ["消耗宝石","宝石×","宝石支付","付费","充值","钻石","付费宝石","有偿","無償","人民币","支付","验证码","验证身份","日期变更","重新登录","通信错误","登录失效"].contains(where:s.has){
            return pause("检测到消费或系统提示，请手动核对后继续")
        }
        if s.has("宝石") && (s.has("购买确认") || !s.has("可使用阿尔法金币")) && !s.has("强化宝石") {
            return pause("检测到宝石提示，请手动核对")
        }
        if s.has("购买确认") && (!inRun || screening || battle.shop.pending==nil || s.has("宝石")) {
            return pause("无法确认是局内金币购买，已暂停")
        }
        if s.has("正在进行数据连接"){return wait("等待游戏连接",15)}
        if s.has("结束确认") {
            if wantRefund && screening && inRun && !refundSent && s.has("将返还迷宫通行证") && s.has("无法获得报酬"),
               !s.has("不返还") && !s.has("不会返还"),
               let ok=s.find("确认",365...445,530...650),s.blue(ok.x-55,ok.y) {
                refundSent=true
                return tap("已确认返还通行证，撤退重刷",ok,2.5)
            }
            return pause("未确认通行证返还或结算方式，请手动检查")
        }
        if s.has("公会选择确认") {
            guard verified,!inRun,tries<limit,
                  let detail=s.find("消耗1张迷宫通行证",90...150),detail.text.contains("【"+guild+"】"),
                  let go=s.find("出发",475...540,630...780),s.blue(go.x-48,go.y)
                else{return pause("未核实公会、难度或通行证消耗，未出发")}
            inRun=true;tries+=1;screening=goal>0
            return tap("\(guild) · 难度 \(difficulty) · 第 \(tries) 次开局",go,3)
        }
        if let cancel=s.find("取消",470...540,300...440),s.find("难度变更",50...95,400...550) != nil {
            guard !inRun else{return pause("对局状态异常")}
            if let row=s.find("难度"+String(difficulty),105...425,280...395) {
                if !s.blue(284,row.y+30) {
                    changing=true
                    return Action("选择难度 \(difficulty)",[284,row.y+30])
                }
                if changing,let change=s.find("变更",480...540,520...650),s.blue(change.x+45,change.y){
                    changing=false
                    return tap("应用难度，稍后复核",change)
                }
                verified=true; changing=false
                return tap("已核实难度 \(difficulty)",cancel)
            }
            let up=difficulty<=2
            return Action("查找难度 \(difficulty)",up ? [415,179,415,419]:[415,419,415,179])
        }
        if s.has("同行的公会"),let level=s.find("难度变更",35...95,785...880),!inRun {
            if !verified{return Action("核对挑战难度",[level.x,40])}
            for button in s.words where button.text=="选择" && (420...480).contains(button.y) && (48...912).contains(button.x) {
                let label=s.words.filter{abs($0.x-button.x)<100 && (351...415).contains($0.y)}.sorted{$0.y<$1.y}.map{$0.text}.joined()
                if label.contains(guild) && s.blue(button.x+40,button.y) {
                    return tap("选择"+guild,button)
                }
            }
            guard shifts<12 else{return pause("未找到"+guild+"，请将目标公会滑到屏幕中央")}
            shifts+=1
            return Action("查找\(guild) · \(shifts)",shifts<=6 ? [750,290,375,290]:[375,290,750,290])
        }
        // The score page also contains "角色加入分数", so it precedes the join popup.
        if inRun && !screening && (s.has("RESULT") || s.has("分数明细") || s.has("踏破分数")) {
            if let next=s.find("下一步",470...590,370...585) {return tap("查看对局结算",next)}
            if let close=s.find("关闭",470...590,370...585) {
                guard s.clearResult else {return wait("未确认第五区通关，不计数，保留结算画面",2)}
                result=true
                return tap("已验证 CLEAR，等待返回主页",close,2.0)
            }
        }
        if inRun,let close=s.find("关闭",360...565,390...570),
           ["出发奖励","角色加入","角色详情","遗物详情","伙伴加入","获得道具","获得了以下","遗物发动","遗物效果","加入了队伍","成为了伙伴","获得报酬"].contains(where:s.has) {
            return tap("关闭奖励或加入提示",close,1.1)
        }
        if s.has("遗物图鉴") && s.has("报酬一览") && s.has("黎明界") {
            if let go=s.find("出发",285...379,505...675),s.has("通行证") {
                if s.ongoing {
                    if inRun && (resuming || returning) && !result && !refundSent {
                        return tap("重新进入挑战中的迷宫",go,2.4)
                    }
                    return pause("检测到挑战中的迷宫，请使用续跑当前局")
                }
                if refundSent {reset()}
                if result {
                    done+=1;tries=0;reset()
                    if done>=queue.count {return Action("已通关 \(done) 局",[],0,0,.finish)}
                }
                if inRun {return pause(resuming ? "请进入正在进行的迷宫，本次续跑不会新开局":"未识别到结算或返还，已停止连续开局")}
                if s.words.contains(where:{$0.text.hasPrefix("0/") && $0.x>600 && $0.y<403}) {return pause("通行证不足")}
                return tap("黎明界主页 · 准备第 \(done+1) 局",go)
            }
            return pause("已有对局，请先在平板上进入该局或手动结算")
        }
        if resuming && s.mapVisible && !s.has("黎明界") && s.node == nil && s.blue(30,25) && s.find("区域",10...55) != nil && !s.words.contains(where:{$0.x>700 && $0.y<40 && $0.text.contains(where:{$0.isNumber})}) {
            return Action("返回初始选人界面",[31,30])
        }
        if s.has("角色选择") && s.has("去邀请") {
            if !inRun {return pause("请从黎明界主页出发，避免误撤已有对局")}
            if screening {
                if returning {screening=false}
                else if let map=s.find("地图",465...550,20...125){
                    return Action("查看第一区开局地图",[map.x,506])
                } else {return wait()}
            }
            guard let count=s.words.first(where:{$0.x>860 && $0.y<145 && $0.text.contains("/3")}),
                  let n=Int(count.text.prefix(1)),n<=3 else{return wait("核对邀请人数")}
            if n==3,let go=s.find("去邀请",455...550,720...890),s.blue(go.x+55,go.y){
                return tap("邀请已选的三名角色",go,1.7)
            }
            guard n<3,n>=lastCount else{return wait("等待选人反馈")}
            guard let (i,role)=s.opening(guild,picked).first else{return pause("可选角色不足，请手动选择")}
            picked.append(i);lastCount=n+1
            return Action("初始选人 \(n+1)/3 · "+(role?.name ?? "候补"),[110+Int((Double(i%8)*105.5).rounded()),220+i/8*105])
        }
        if inRun && screening && s.mapVisible {
            if !scanned {
                scanned=true
                return Action("向右查看第一区中段",[812,354,353,354],1.4)
            }
            let m=s.features
            guard m.total>=3 else {return wait("地图节点不足，等待识别")}
            let ok=[true,m.link>0,m.link>=2,m.event>=2,m.event>=3][goal]
            let info="连结 \(m.link) · 事件 \(m.event)"
            if ok && !wantRefund {
                returning=true
                return Action(info+" · 开局符合条件，返回选人",[31,30])
            }
            if refundSent {return wait("等待返还通行证")}
            guard tries<limit else{return pause(info+" · 已达筛选上限，保留本局，请停止或手动处理")}
            guard let leave=s.find("撤退",515...565,615...735),s.has("无报酬") else{return wait("核对撤退按钮")}
            wantRefund=true
            return tap(info+" · 核对撤退提示",leave)
        }
        if inRun && !screening {
            if s.has("宝箱开封结果"),s.has("已开封"),let ok=s.find("确认",455...560,377...583){return tap("领取宝箱奖励",ok)}
            if s.joining {return Action("角色加入动画",[465,293],2,12)}
            return battle.decide(s)
        }
        return wait("请停在黎明界迷宫主页")
    }
}

extension Screen {
    var mapVisible:Bool {
        (has("区域") || has("迷宫遗物")) && (has("无报酬") || has("撤退")) && (has("有报酬") || has("返回")) && !has("确认") && !has("关闭") && !has("选择")
        && bright(716,544)
    }
    var roster:[Int] {
        (0..<24).filter{i in
            let x=110+Int((Double(i%8)*105.5).rounded()),y=220+i/8*105
            var n=0
            for dx in stride(from:-36,through:36,by:9) {
                for dy in stride(from:-30,through:30,by:10) {
                    let (r,g,b)=rgb(x+dx,y+dy)
                    if max(r,g,b)-min(r,g,b)>32 {n+=1}
                }
            }
            return n>12
        }
    }
}
