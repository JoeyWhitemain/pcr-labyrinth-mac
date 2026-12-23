import Foundation
import CoreGraphics

let args=Array(CommandLine.arguments.dropFirst())
let diagnostic=ProcessInfo.processInfo.environment["DAWN_CAPTURE"]
let output=NSLock()
func send(_ key:String,_ value:String) {
    output.lock(); defer {output.unlock()}
    print(key+"\t"+value.replacingOccurrences(of:"\n",with:" "))
    fflush(stdout)
}
class Control {
    private let lock=NSLock()
    private var paused=false, stopped=false, generation=0
    func change(_ cmd:String) {
        lock.lock();defer{lock.unlock()}
        generation+=1
        if cmd=="stop" {stopped=true;return}
        paused=cmd=="hold" || !paused
        send("pause",paused ? "yes":"no")
    }
    func current() -> Int? {
        lock.lock();defer{lock.unlock()}
        if stopped {exit(0)}
        return paused ? nil:generation
    }
}
let control=Control()
func adb(_ a:String...) throws -> Data {
    let p=Process(), out=Pipe()
    p.executableURL=URL(fileURLWithPath:args[0])
    p.arguments=["-s",args[1]]+a
    p.standardInput=FileHandle.nullDevice
    p.standardError=FileHandle.nullDevice
    p.standardOutput=out
    p.qualityOfService = .userInitiated
    try p.run()
    DispatchQueue.global().asyncAfter(deadline:.now()+14){if p.isRunning {p.terminate()}}
    let data=out.fileHandleForReading.readDataToEndOfFile()
    p.waitUntilExit()
    guard p.terminationStatus==0 else {
        let op=a.first=="exec-out" ? "截图":a.contains("input") ? "触控":"前台检查"
        let why=p.terminationReason == .uncaughtSignal ? "超时":"失败"
        throw Issue("ADB "+op+why+"，请检查 USB 连接和调试授权")
    }
    return data
}
func foreground() throws -> Bool {
    let window=String(decoding:try adb("shell","dumpsys window | grep mCurrentFocus"),as:UTF8.self)
    return window.split(separator:"\n").contains {
        $0.contains("mCurrentFocus=Window") && $0.contains(" com.bilibili.priconne.m4399/com.bilibili.priconne.MainActivity}")
    }
}
func capture() throws -> CGImage {
    let raw:Data
    do {raw=try adb("exec-out","screencap")}
    catch {
        send("log","截图传输中断，正在重试一次")
        guard try foreground() else {throw Issue("游戏不在前台")}
        raw=try adb("exec-out","screencap")
    }
    let offset=raw.count-2880*1800*4
    guard [12,16].contains(offset),raw.prefix(12)==Data([64,11,0,0,8,7,0,0,1,0,0,0]),
          let provider=CGDataProvider(data:raw.dropFirst(offset) as CFData),
          let im=CGImage(width:2880,height:1800,bitsPerComponent:8,bitsPerPixel:32,bytesPerRow:2880*4,
            space:CGColorSpaceCreateDeviceRGB(),bitmapInfo:CGBitmapInfo(rawValue:CGImageAlphaInfo.noneSkipLast.rawValue),
            provider:provider,decode:nil,shouldInterpolate:true,intent:.defaultIntent)
        else {throw Issue("需要原生 2880 × 1800 横屏，已停止操作")}
    return bitmap(im,1440,900).makeImage()!
}
func hold(_ msg:String){
    send("info",msg);send("log",msg);control.change("hold")
}
func run() throws {
    if args.first=="--test" {try tests();return}
    if args.first=="--inspect" {
        for f in args.dropFirst() {
            try autoreleasepool {
                let s=try Screen(loadImage(f))
                var plan=Plan()
                plan.inRun=true
                print((f as NSString).lastPathComponent, plan.decide(s),s.features)
                if s.has("去邀请") { print(s.opening(guilds[2],[]).prefix(6).map{"\($0.0):"+($0.1?.name ?? "?")}) }
            }
        }
        return
    }
    guard args.count==7 else { throw Issue("参数不完整") }
    let activity=ProcessInfo.processInfo.beginActivity(options:[.userInitiated,.idleSystemSleepDisabled],reason:"本地视觉识别")
    defer {ProcessInfo.processInfo.endActivity(activity)}
    guard Strategy.shared.roles.count>300 else {throw Issue("缺少角色资料")}
    let dry=args[2]=="read"
    var plan=Plan()
    if !dry {
        guard ["run","resume"].contains(args[2]),let difficulty=Int(args[3]),(1...5).contains(difficulty),
              let limit=Int(args[4]),(1...100).contains(limit), let goal=Int(args[5]),(0...4).contains(goal)
        else {throw Issue("难度或筛选参数无效")}
        let counts=args[6].split(separator:",").compactMap{Int($0)}
        guard counts.count==guilds.count,counts.allSatisfy({(0...999).contains($0)}),counts.reduce(0,+)>0
            else {throw Issue("公会局数无效")}
        plan.queue=zip(guilds,counts).flatMap{Array(repeating:$0.0,count:$0.1)}
        if args[2]=="resume" {plan.queue=[plan.queue[0]];plan.inRun=true;plan.tries=limit;plan.resuming=true}
        plan.difficulty=difficulty; plan.limit=limit; plan.goal=goal
    }
    DispatchQueue.global().async {
        while let cmd=readLine(){control.change(cmd)}
        control.change("stop")
    }
    send("pause",dry ? "off":"no")
    var candidate:[Int]?
    var previous="", repeatCount=0, turn=0, epoch=0
    while true {
        guard let token=control.current() else {Thread.sleep(forTimeInterval:0.15);continue}
        if token != epoch {
            repeatCount=0;previous="";epoch=token;candidate=nil
            if !plan.inRun {plan.verified=false;plan.shifts=0}
        }
        let delay:Double=try autoreleasepool {
            guard try foreground() else {
                if dry {send("frame","-");send("info","请打开 4399 版公主连结并保持前台");return 2}
                hold("游戏不在前台，请切回游戏后继续");return 1
            }
            let image=try capture()
            let screen=try Screen(image)
            guard control.current()==token else{return 0}
            guard try foreground() else {return 0}
            if let dir=diagnostic {
                turn+=1
                try encode(image,png:true).write(to:URL(fileURLWithPath:dir+"/v"+String(turn)+".png"))
                print(screen.words.map{"\($0.x),\($0.y)"+$0.text}.joined(separator:" "))
            } else {
                send("frame",encode(bitmap(image,672,420).makeImage()!).base64EncodedString())
            }
            var proposal=plan
            let action=dry ? wait(screen.summary):proposal.decide(screen)
            // The cleared platform still glows for a moment behind incoming reward cards.
            if !dry && screen.mapVisible && action.kind == .touch && !plan.screening && action.points.count==2 {
                if let last=candidate, abs(last[0]-action.points[0])<15,abs(last[1]-action.points[1])<45 {
                    candidate=nil
                }else{
                    candidate=action.points
                    send("info","等待可选节点稳定")
                    return 0.25
                }
            }else{candidate=nil}
            send("info",action.name)
            if previous != action.name {send("log",action.name);repeatCount=0}
            previous=action.name
            send("batch","\(dry ? "只读识别":proposal.inRun && !proposal.screening ? "RUNNING_LABYRINTH":"REROLLING") \(proposal.done)")
            if dry{return 1}
            repeatCount+=1
            if action.kind == .finish {send("finished",action.name);exit(0)}
            if action.kind == .hold || repeatCount>action.maxRepeats {
                hold(action.kind == .hold ? action.name:"页面未推进，请核对画面，手动处理后继续");return 0
            }
            if action.kind == .touch {
                guard action.points.count==2 || action.points.count==4,
                      action.points.enumerated().allSatisfy({$0.element>0 && $0.element<($0.offset%2==0 ? 960:600)})
                      else {throw Issue("点击超出画面范围")}
                guard try foreground(),control.current()==token else{return 0}
                let v=action.points.map{String($0*3)}
                if v.count==2 {_ = try adb("shell","input","tap",v[0],v[1])}
                else {_ = try adb("shell","input","swipe",v[0],v[1],v[2],v[3],"750")}
            }
            plan=proposal
            return action.delay
        }
        Thread.sleep(forTimeInterval:delay)
    }
}
do {try run()} catch {send("error",error.localizedDescription);exit(1)}
