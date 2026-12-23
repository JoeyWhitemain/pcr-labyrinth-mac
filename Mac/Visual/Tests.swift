import Foundation

func tests() throws {
    func check(_ ok:Bool,_ message:String) throws {
        if !ok {throw Issue("自检未通过 · "+message)}
    }
    func word(_ name:String,_ x:Int=480,_ y:Int=120)->Word {Word(x:x,y:y,text:name)}
    let home=Screen([word("黎明界迷宫"),word("遗物图鉴"),word("报酬一览"),word("持有通行证"),word("出发",588,331)])
    var result=Screen([word("RESULT"),word("分数明细"),word("角色加入分数"),word("关闭",479,551)])
    result.words += [word("CLEAR",240,120),word("首领",599,425),word("3,000",800,425)]
    let confirm=Screen([word("公会选择确认"),word("将消耗1张迷宫通行证和【美食殿堂】一同出发。"),word("出发",704,505)])
    let refund=Screen([word("结束确认"),word("无法获得报酬"),word("确认",588,400)])
    func enabled(_ s:Screen,_ x:Int,_ y:Int)->Screen {
        var copy=s
        let offset=(y*960+x)*4
        copy.pixels[offset+1]=146
        copy.pixels[offset+2]=240
        return copy
    }
    var p=Plan();p.queue=[guilds[0]]
    try check(p.decide(confirm).kind == .hold,"未核实难度")
    try check(p.decide(Screen([word("购买确认"),word("宝石")])).kind == .hold,"消费拦截")
    try check(p.decide(Screen([])).points.isEmpty,"未知页")
    p.inRun=true;p.screening=true;p.wantRefund=true
    try check(p.decide(refund).kind == .hold,"无返还提示不得撤退")
    try check(p.decide(home).kind == .hold,"未结算不得再开局")
    var refundable=refund
    refundable.words.append(word("将返还迷宫通行证。"))
    refundable=enabled(refundable,533,400)
    try check(p.decide(refundable).points==[588,400] && p.refundSent,"明确返票")
    try check(p.decide(refundable).kind == .hold,"不得重复确认")
    p.tries=1
    try check(p.decide(home).kind == .touch && !p.inRun && p.done==0 && p.tries==1,"重刷保留次数")
    p.verified=true
    let ready=enabled(confirm,656,505)
    try check(p.decide(ready).kind == .touch && p.tries==2 && p.inRun,"开局记录")
    try check(p.decide(ready).kind == .hold,"不得重复出发")
    p.reset();p.queue=[guilds[1]]
    p.verified=true
    try check(p.decide(ready).kind == .hold,"公会不匹配")
    p.resuming=true;p.inRun=true
    try check(p.decide(home).kind == .hold,"续跑不另开局")
    p=Plan()
    p.reset();p.queue=[guilds[0],guilds[0],guilds[1]]
    for i in 0..<3 {
        p.inRun=true
        for _ in 0..<2 {_ = p.decide(result)}
        try check(p.done==i,"结算去重")
        let a=p.decide(home)
        try check(p.done==i+1 && a.kind == (i==2 ? .finish:.touch),"多局调度")
        if i==1 {try check(p.guild==guilds[1],"切换公会")}
    }
    var battle=Battle()
    var locked=Screen([word("首领",740,342)])
    for y in 255...339 {
        for x in 430...530 {
            let start=(y*960+x)*4
            locked.pixels[start+1]=218
            locked.pixels[start+2]=254
        }
    }
    try check(locked.node?.points.first==480,"先走首领前的发光格")
    let loss=Screen([word("战斗失败"),word("重新挑战",815,547),word("结束",576,547)])
    try check(battle.decide(loss).points==[815,547],"重试")
    battle.awaitingRetry=false
    try check(battle.decide(loss).kind == .hold,"战败保留")
    print("视觉状态机自检通过")
}
