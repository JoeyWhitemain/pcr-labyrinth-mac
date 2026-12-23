import SwiftUI
import AppKit
import Security
import CryptoKit

let resources = Bundle.main.resourceURL!
let adb = resources.appendingPathComponent("adb")
let store = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("DawnLabyrinth")
let stages = ["REROLLING":"筛选开局","INVALIDATING_OLD_CLIENT_SESSION":"重启游戏","RUNNING_LABYRINTH":"探索迷宫","RECORDING_RESULT":"记录结果","PAUSED":"任务暂停","FAILED":"任务失败","COMPLETED":"批量完成"]
let pages = ["HOME_ANNOUNCEMENT":"主页公告","HOME":"游戏主页","ADVENTURE":"冒险","DAWN_REALM_HOME_IDLE":"黎明界主页","DAWN_REALM_HOME_ACTIVE":"黎明界进行中","NODE_SELECTION":"地图选点","UNKNOWN":"等待识别","TITLE_WAITING_TAP":"标题画面","BATTLE_IN_PROGRESS":"战斗中","SHOP":"商店","INITIAL_CHARACTER_SELECTION":"初始选人","BATTLE_TEAM_SELECTION":"队伍编组"]
struct Failure: LocalizedError {
    let message:String
    init(_ message:String){self.message=message}
    var errorDescription:String? {message}
}
func keychainKey(_ create:Bool) throws -> Data {
    let query:[String:Any] = [kSecClass as String:kSecClassGenericPassword,
        kSecAttrService as String:"local.dawn.labyrinth",kSecAttrAccount as String:"local-storage"]
    var lookup = query
    lookup[kSecReturnData as String]=true
    var result:CFTypeRef?
    let status=SecItemCopyMatching(lookup as CFDictionary,&result)
    if status == errSecSuccess, let key=result as? Data, key.count==32 {return key}
    guard create && status == errSecItemNotFound else {throw Failure("无法读取钥匙串。请解锁或允许访问本机存储密钥。")}
    let key=SymmetricKey(size:.bits256).withUnsafeBytes{Data($0)}
    var entry=query
    entry[kSecValueData as String]=key
    entry[kSecAttrLabel as String]="黎明界助手 · 本机存储密钥"
    guard SecItemAdd(entry as CFDictionary,nil)==errSecSuccess else {throw Failure("未能保存钥匙串密钥")}
    return key
}

@MainActor final class Model: ObservableObject {
    @Published var config:Config {didSet {if let data=try? JSONEncoder().encode(config){UserDefaults.standard.set(data,forKey:"settings")}}}
    @Published var serial=""
    @Published var device="正在检测 USB 平板"
    @Published var status="待机"
    @Published var trialLimit=3
    @Published var retryNonBoss=false
    @Published var info="可先使用只读识别检查游戏画面"
    @Published var secret=""
    @Published var pasted=false
    func pasteToken() throws {
        // Only read plain text on the user's explicit paste action.
        guard let value=NSPasteboard.general.string(forType:.string),!value.isEmpty else {
            throw Failure("剪贴板中没有可粘贴的文本，原输入未改变。")
        }
        pasted=true
        secret=value
    }
    func clearToken() {secret="";pasted=false}
    @Published var saved=""
    struct LogEntry: Identifiable { let id=UUID(); let text:String }
    @Published var lines=[LogEntry]()
    @Published var image:NSImage?
    @Published var busy=false
    @Published var stopping=false
    @Published var isDry=false
    @Published var resuming=false
    @Published var reading=false
    @Published var replace=false
    var held=false
    var requestedRelease=false
    var releaseReceipt:String?
    @Published var paused=false
    @Published var canPause=false
    @Published var done=0
    @Published var night=false
    var nightLog:FileHandle?
    var nightStage=""
    var nightGuild:Int? {
        let active=config.counts.indices.filter {config.counts[$0]>0}
        return active.count==1 ? active.first:nil
    }
    func recordNight(_ text:String) {
        guard let f=nightLog else{return}
        let line=Date().ISO8601Format()+" "+text+"\n"
        do {try f.write(contentsOf:Data(line.utf8))}
        catch {try? f.close();nightLog=nil;lines.append(LogEntry(text:"夜间摘要写入失败，请查看引擎日志"))}
    }
    func closeNight() {
        recordNight("结束 "+status+" 已通关 "+String(done))
        try? nightLog?.close()
        nightLog=nil;night=false;nightStage=""
    }
    var child:Process?, channel:Pipe?, activity:NSObjectProtocol?
    var scanning=false, hasError=false, finished=false
    init(){
        let value=UserDefaults.standard.data(forKey:"settings").flatMap{try? JSONDecoder().decode(Config.self,from:$0)}
        var migrated=(value?.counts.count==10 ? value:nil) ?? Config()
        if migrated.originalMode != true {
            migrated.originalMode=true
            migrated.counts=Config().counts
            migrated.clearOnly=true
            migrated.visual=false
            migrated.difficulty=5
            migrated.clears=true
            if let data=try? JSONEncoder().encode(migrated) {UserDefaults.standard.set(data,forKey:"settings")}
        }
        config=migrated
        saved=UserDefaults.standard.string(forKey:"saved") ?? ""
        scan()
    }
    func scan(){
        guard !scanning && !busy else{return}
        scanning=true
        DispatchQueue.global(qos:.utility).async {
            let p=Process(), out=Pipe()
            p.executableURL=adb; p.arguments=["devices","-l"]; p.standardOutput=out; p.standardError=FileHandle.nullDevice
            var response=""
            do {try p.run(); response=String(decoding:out.fileHandleForReading.readDataToEndOfFile(),as:UTF8.self); p.waitUntilExit()} catch {}
            let rows=response.split(separator:"\n").map{$0.split(whereSeparator:{$0.isWhitespace}).map(String.init)}
            let connected=rows.filter{$0.count>=2 && $0[1]=="device" && $0.contains(where:{$0.hasPrefix("usb:")})}
            let unauthorized=response.contains("unauthorized")
            DispatchQueue.main.async {
                self.scanning=false
                guard !self.busy else{return}
                self.serial=connected.count==1 ? connected[0][0]:""
                if connected.count==1 {
                    let name=connected[0].first(where:{$0.hasPrefix("model:")}).map{String($0.dropFirst(6))} ?? "安卓平板"
                    self.device="USB 已连接  ·  "+name
                }else{self.device=connected.count>1 ? "请只连接一台 USB 设备":unauthorized ? "请在平板上允许 USB 调试":"等待 USB 平板 · 请开启 USB 调试"}
            }
        }
    }
    var accountInput:ChannelInput { ChannelInput(uid:config.uid, token:secret, saved:saved) }
    var known:Bool {accountInput.known}
    var loginIssue:String? {serial.isEmpty ? device : accountInput.issue}
    var batchIssue:String? {
        if !config.visual, let issue=loginIssue {return issue}
        return config.batchIssue
    }
    var valid:Bool {batchIssue == nil}
    func log(_ msg:String){
        if night && msg.range(of:"(?i)token|uid|key|cookie|凭据|账号|玩家|https?://|[0-9]{9,}|[a-zA-Z0-9_+/=-]{30,}",options:.regularExpression)==nil {
            recordNight(String(msg.prefix(320)))
        }
        let t=Date().formatted(.dateTime.hour(.twoDigits(amPM:.omitted)).minute(.twoDigits).second(.twoDigits))
        lines.append(LogEntry(text:t+"  "+msg))
        if lines.count>250 {lines.removeFirst()}
    }
    func receive(_ line:String){
        let pair=line.split(separator:"\t",maxSplits:1)
        guard pair.count==2 else{return}
        let value=String(pair[1])
        switch pair[0] {
        case "released":releaseReceipt=value;log(value)
        case "releasing":requestedRelease=true;stopping=true;status="正在释放平板"
        case "frame":image=Data(base64Encoded:value).flatMap{NSImage(data:$0)}
        case "saved":saved=accountInput.uid;clearToken();UserDefaults.standard.set(saved,forKey:"saved")
        case "error":hasError=true;info=value;log(value)
        case "finished":finished=true;info=value;log(value)
        case "held":held=true;info=value;log(value)
        case "batch":
            if night && nightStage != value {nightStage=value;recordNight("批次 "+value)}
            let fields=value.split(separator:" ").map(String.init)
            if fields.count>=2 {status=stages[fields[0]] ?? fields[0];done=Int(fields[1]) ?? 0}
        case "pause": canPause=value != "off"; paused=value=="yes"
        case "info":info=value
        case "log":
            if value.hasPrefix("页面切换：") {
                let page=String(value.dropFirst(5))
                status=pages[page] ?? page
                log("已识别 · "+status)
            }else{log(value); if image==nil{info=value}}
        default:break
        }
    }
    func start(_ dry:Bool, resume:Bool=false, login:Bool=false, overnight:Bool=false, trial:Int=0) {
        guard !busy && !serial.isEmpty else{return}
        if login {
            guard !config.visual,loginIssue == nil else{return}
        }else if !dry && !(resume && config.visual) && !valid {return}
        do {
            var cutoff:Date?
            if overnight {
                guard !dry,!login,!resume,!config.visual,nightGuild != nil,!replace else{return}
                let now=Date(), calendar=Calendar.current
                guard let end=calendar.nextDate(after:now,matching:DateComponents(hour:7,minute:15),matchingPolicy:.nextTime),
                      end.timeIntervalSince(now)<=12*3600 else{throw Failure("请在晚上 19:15 至次日 07:15 之间启动夜间循环")}
                cutoff=end
            }
            let p=Process(), stdout=Pipe(), stdin=Pipe()
            var payload=Data()
            if config.visual {
                p.executableURL=resources.appendingPathComponent("Visual")
                p.environment=ProcessInfo.processInfo.environment.filter{$0.key != "DAWN_CAPTURE"}
                let counts=resume ? "0,0,1,0,0,0,0,0,0,0":config.counts.map(String.init).joined(separator:",")
                p.arguments=[adb.path,serial,dry ? "read":resume ? "resume":"run", String(config.difficulty),String(config.limit),String(config.filter),counts]
            }else{
                let input=accountInput
                let uidHash=SHA256.hash(data:Data(input.uid.utf8)).map{String(format:"%02x",$0)}.joined()
                let root=store.appendingPathComponent(dry ? "Preview":uidHash)
                try FileManager.default.createDirectory(at:root,withIntermediateDirectories:true,attributes:[.posixPermissions:0o700])
                if !dry { payload=try input.payload(key:keychainKey(!known)) }
                let lib=resources.appendingPathComponent("native").path
                p.executableURL=resources.appendingPathComponent("runtime/bin/java")
                p.arguments=["-Xmx1536m","-Djava.awt.headless=true","-Dfile.encoding=UTF-8","-Dskiko.library.path="+lib,
                             "-Donnxruntime.native.path="+lib,"-Dandroidx.sqlite.driver.bundled.path="+lib,
                             "-Dlimingjie.nn.bundle="+resources.appendingPathComponent("models/r3_v3_a128_b128_dist4_s45").path,
                             "-cp",resources.appendingPathComponent("mac.jar").path+":"+resources.path+"/app/*","Main",root.path,adb.path,dry ? "dry":login ? "login":"run",serial]+(login ? config.readArgs : config.args)+[resume ? "resume":replace && !login ? "replace":"keep",config.scoreGate]
                p.arguments?.insert("-Ddawn.fifthPercent=\(config.fifthPercent)",at:0)
                if trial>0 {
                    guard (1...3).contains(trial),resume,!dry,!login,!overnight else {return}
                    p.arguments?.insert("-Ddawn.trial=\(trial)",at:0)
                    if retryNonBoss {
                        p.arguments?.insert("-Ddawn.nonBossTrial=true",at:0)
                        retryNonBoss=false
                    }
                }
                if let cutoff,let idx=nightGuild {
                    guard Date()<cutoff else{throw Failure("已超过夜间开局时限")}
                    p.arguments?.insert("-Ddawn.lastCycleMillis="+String(Int64(cutoff.timeIntervalSince1970*1000)),at:0)
                    let dir=store.appendingPathComponent("Night")
                    try FileManager.default.createDirectory(at:dir,withIntermediateDirectories:true,attributes:[.posixPermissions:0o700])
                    let file=dir.appendingPathComponent("night-\(Int(Date().timeIntervalSince1970)).log")
                    guard FileManager.default.createFile(atPath:file.path,contents:nil,attributes:[.posixPermissions:0o600]) else{throw Failure("无法创建夜间日志")}
                    nightLog=try FileHandle(forWritingTo:file)
                    night=true
                    recordNight("开始 "+guilds[idx]+" "+config.args.joined(separator:" ")+" "+config.scoreGate+" 停止开局 "+cutoff.ISO8601Format())
                }
                p.currentDirectoryURL=root
            }
            p.qualityOfService = .userInitiated
            p.standardInput=stdin;p.standardOutput=stdout;p.standardError=FileHandle.nullDevice
            try p.run()
            busy=true;reading=login;held=false;replace=false;stopping=false;paused=false;canPause=false;hasError=false;finished=false;isDry=dry;resuming=resume
            requestedRelease=false;releaseReceipt=nil
            child=p;channel=stdin;done=0;image=nil;lines=[];status="正在连接";info="正在准备识别引擎"
            if let cutoff {
                let end=cutoff.addingTimeInterval(45*60)
                DispatchQueue.main.asyncAfter(wallDeadline:.now()+max(0,end.timeIntervalSinceNow)){[weak self,weak p] in
                    guard let self,let p,self.child === p,self.night,p.isRunning else{return}
                    self.log("已到 08:00，停止夜间任务，不撤退")
                    self.stop()
                }
            }
            activity=ProcessInfo.processInfo.beginActivity(options:[.idleSystemSleepDisabled,.userInitiated],reason:"黎明界迷宫任务")
            if trial>0 { log("本次核验续跑最多新增 \(trial) 次通关，达到上限后不再筛图") }
            log(overnight ? "夜间循环已启动，07:15 停止开新局，08:00 最晚停止":dry ? "只读识别，不发送游戏操作":login ? "登录并读取当前对局，不撤退或开局":resume ? (config.visual ? "仅续跑当前局，第五区通关后停止":"核验暂停对局，核验不符时停止"):"已启动批量任务，目标共 "+String(config.total)+" 局")
            DispatchQueue.global(qos:.userInitiated).async {
                var buffer=Data()
                let reader=stdout.fileHandleForReading
                while true{
                    let data=reader.availableData
                    if data.isEmpty{break}
                    buffer.append(data)
                    while let i=buffer.firstIndex(of:10){
                        let line=String(decoding:buffer[..<i],as:UTF8.self)
                        buffer.removeSubrange(...i)
                        DispatchQueue.main.async{self.receive(line)}
                    }
                }
                p.waitUntilExit()
                DispatchQueue.main.async {
                    if let a=self.activity {ProcessInfo.processInfo.endActivity(a);self.activity=nil}
                    self.busy=false;self.child=nil;self.channel=nil;self.canPause=false;self.paused=false
                    if self.requestedRelease {
                        self.status=self.releaseReceipt == nil ? "已停止 · 存档待核验":"已暂停 · 已释放平板"
                        self.info=self.releaseReceipt ?? "引擎已退出，未确认本局写入。请使用「核验续跑」检查。"
                        self.image=nil
                    }
                    else if self.stopping {self.status="已停止";self.info="任务已停止"}
                    else if self.held {self.status="已暂停 · 保留本局"}
                    else if self.hasError || p.terminationStatus != 0 || (!dry && !self.finished) {
                        self.status="任务中止"
                        if !self.hasError {self.info="引擎已退出，请查看运行日志";self.log(self.info)}
                    }else{self.status=dry ? "检测结束":login ? "读取完成":"批量完成"}
                    self.stopping=false
                    if self.night {self.closeNight()}
                }
            }
            if !payload.isEmpty{try stdin.fileHandleForWriting.write(contentsOf:payload)}
        } catch {status="无法启动";info=error.localizedDescription;log(info);if busy{stop()}else if night{closeNight()}}
    }
    func stop(release:Bool=false){
        guard let p=child, !stopping else{return}
        requestedRelease=release
        stopping=true;status=release ? "正在释放平板":"正在停止"
        try? channel?.fileHandleForWriting.write(contentsOf:Data((release ? "hold\n":"stop\n").utf8))
        DispatchQueue.main.asyncAfter(deadline:.now()+(release ? 12:6)){if p.isRunning {p.terminate()}}
    }
    func toggle(){try? channel?.fileHandleForWriting.write(contentsOf:Data("pause\n".utf8))}
}

struct Panel<Content:View>:View {
    let title:String, icon:String
    @ViewBuilder var content:Content
    var body:some View {
        VStack(alignment:.leading,spacing:12) {
            Label(title,systemImage:icon).font(.headline)
            content
        }.padding(16).frame(maxWidth:.infinity,alignment:.leading)
        .background(.background,in:RoundedRectangle(cornerRadius:14))
        .overlay(RoundedRectangle(cornerRadius:14).stroke(.secondary.opacity(0.16)))
    }
}
struct Home:View {
    @ObservedObject var m:Model
    @State private var confirm=false
    @State private var nightConfirm=false
    @State private var loginConfirm=false
    @State private var loginError:String?
    @State private var resume=false
    @State private var showHelp=false
    @FocusState var focused:Bool
    let timer=Timer.publish(every:3,on:.main,in:.common).autoconnect()
    var body:some View {
        VStack(spacing:16){
            HStack(spacing:12){
                Image(nsImage:NSApp.applicationIconImage).resizable().frame(width:46,height:46)
                VStack(alignment:.leading,spacing:3){
                    Text("黎明界助手").font(.title2.bold())
                    Text("公主连结  ·  4399 渠道服").foregroundStyle(.secondary)
                }
                Spacer()
                Circle().fill(m.serial.isEmpty ? Color.orange:Color.green).frame(width:8,height:8)
                Text(m.device).fontWeight(.medium)
                Button {m.scan()} label:{Image(systemName:"arrow.clockwise")}.disabled(m.busy)
                Button {showHelp=true} label:{Image(systemName:"questionmark.circle")}.help("使用说明")
            }
            HStack(alignment:.top,spacing:16){
                ScrollView {
                    VStack(spacing:12){
                        Panel(title:"运行模式",icon:"eye"){
                            Picker("运行模式",selection:$m.config.visual){
                                Text("4399 原版协议").tag(false)
                                Text("纯视觉（实验）").tag(true)
                            }.labelsHidden().pickerStyle(.segmented)
                            if m.config.visual {
                                Text("沿用平板登录状态。仅击败第五区首领并确认 CLEAR 后计数。").font(.caption).foregroundStyle(.secondary)
                            }
                        }
                        if !m.config.visual {account}
                        guildPanel
                        if m.config.visual {visualSettings} else {settings}
                    }.padding(1)
                }.scrollIndicators(.automatic).frame(width:402).disabled(m.busy)
                VStack(spacing:12){
                    preview
                    activity
                }
            }
            HStack(spacing:10) {
                if m.busy {
                    ProgressView().controlSize(.small)
                    if m.night {Text("夜间循环 · 07:15 收尾").foregroundStyle(.secondary)}
                    Text(m.stopping ? "正在停止":m.isDry ? "只读识别中":m.reading ? "正在登录读取":m.paused ? "已暂停":"任务运行中").fontWeight(.medium)
                    Spacer()
                    if !m.isDry && !m.reading {
                        Button(m.paused ? "继续":"短暂停"){m.toggle()}.disabled(!m.canPause || m.stopping)
                            .help("保留识别进程。需要使用平板时请选择暂停并释放")
                        if !m.config.visual {
                            Button("暂停并释放平板"){m.stop(release:true)}.disabled(m.stopping)
                                .keyboardShortcut("p",modifiers:[.command,.shift])
                                .help("停止自动操作并结束引擎。返回后请核验续跑")
                        }
                    }
                    Button("停止任务",role:.destructive){m.stop()}.disabled(m.stopping).keyboardShortcut(".",modifiers:.command)
                }else{
                    Text(m.batchIssue ?? "共 \(m.config.total) 局  ·  难度 \(m.config.difficulty)").foregroundStyle(.secondary)
                    Spacer()
                    Button("只读识别"){m.start(true)}.disabled(m.serial.isEmpty)
                    if m.config.visual {
                        Button("续跑当前局"){resume=true}.disabled(m.serial.isEmpty)
                    }else{
                        Button("核验续跑"){focused=false;resume=true}.disabled(!m.valid || m.serial.isEmpty)
                        Button("夜间循环"){focused=false;nightConfirm=true}
                            .disabled(!m.valid || m.serial.isEmpty || m.nightGuild==nil || m.replace)
                            .help("只选一个公会并关闭放弃已有对局。按公会次数上限运行。")
                    }
                    Button {focused=false;confirm=true} label:{Label("启动批量任务",systemImage:"play.fill")}.buttonStyle(.borderedProminent)
                        .disabled(!m.valid || m.serial.isEmpty)
                }
            }.controlSize(.large)
        }.padding(20).frame(minWidth:960,minHeight:710)
        .background(Color(nsColor:.windowBackgroundColor))
        .onReceive(timer){_ in m.scan()}
        .alert("请检查渠道账号",isPresented:Binding(get:{loginError != nil},set:{if !$0 {loginError=nil}})){
            Button("知道了",role:.cancel){}
        } message:{Text(loginError ?? "")}
        .alert("登录 4399 并读取当前对局？",isPresented:$loginConfirm){
            Button("取消",role:.cancel){}
            Button("登录并读取"){m.start(false,login:true)}
        }message:{
            Text("先核对本机加密保存的内容，再向游戏服提交渠道凭据。请确认只粘贴了完整 Token。平板可能需要重新登录，不会撤退或开局。")
        }
        .alert("启动夜间循环？",isPresented:$nightConfirm){
            Button("取消",role:.cancel){}
            Button("确认夜间启动"){m.start(false,overnight:true)}
        }message:{
            Text("\(guilds[m.nightGuild ?? 0]) · 难度 \(m.config.difficulty) · 目标 \(m.config.target) 分 · \(m.config.strict ? "严格概率筛图":"按当前筛图设置")。最多通关 \(m.config.total) 次，07:15 后不再启动下一局，08:00 停止。保留已有对局。使用通行证及局内金币，追分可能撤退重刷。战败重试耗尽会暂停。")
        }
        .alert("启动 \(m.config.total) 局批量任务？",isPresented:$confirm){
            Button("取消",role:.cancel){}
            Button("确认启动",role:.destructive){m.start(false)}
        }message:{
            Text(m.config.visual ? "请停在黎明界迷宫主页。每局出发会使用通行证。筛选时仅在明确提示返还通行证后撤退。仅计第五区通关。战败换阵重试一次，仍失败会暂停保留本局。自动购买仅限局内阿尔法金币。自动操作可能导致账号受限。":(m.replace ? "已允许放弃正在进行的对局。":"如有进行中的对局，助手会停止并保留它。")+"请确认平板账号与渠道 UID 一致。助手将登录、重启游戏、筛图并使用通行证及局内金币。"+(m.config.target>0 ? "追分目标为 \(m.config.target) 分，途中可能撤退重刷。":"")+"非官方接口可能导致账号受限。")
        }
        .alert("继续平板上正在进行的一局？",isPresented:$resume){
            Button("取消",role:.cancel){}
            if !m.config.visual {
                Button("本次最多通关 \(m.trialLimit) 次"){m.start(false,resume:true,trial:m.trialLimit)}
            }
            Button(m.config.visual ? "继续本局":"继续原队列"){m.start(false,resume:true)}
        }message:{
            Text(m.config.visual ? "请先进入当前局的地图、编组或战斗画面。续跑会跳过筛选和公会队列，本局通过第五区后停止。战败重试后仍未通过会暂停。可能使用局内阿尔法金币。" : "将登录并重启游戏，仅在服务器确认同一局时恢复原批次。"+(m.retryNonBoss ? "限次续跑时，普通和 EX 战重试耗尽将放弃本局重刷。首领战不受影响。" : "")+"核验不符会停止。恢复后继续使用当前追分设置，可能撤退重刷并使用通行证、局内金币。")
        }
        .sheet(isPresented:$showHelp){
            VStack(alignment:.leading,spacing:16){
                Text("首次使用").font(.title2.bold())
                Text("1. 用 USB 连接平板，解锁并允许 USB 调试。请保持原生 2880 × 1800 横屏，关闭分屏和悬浮遮挡。")
                Text("2. 登录 4399 版公主连结，保持自动战斗开启。建议备战按等级降序排列，关闭角色加入动画可节省时间。")
                if m.config.visual {
                    Text("3. 在黎明界主页点击只读识别，核对画面后停止。选择公会局数、难度和开局条件，点击启动批量任务。")
                    Text("4. 只检查第一区画面中可见的连结和事件节点。达到上限仍未命中会暂停并保留本局。可停止后用续跑当前局继续。")
                }else{
                    Text("3. 填入本人渠道 UID 和 access_key，点「登录并读取」核对玩家 ID 尾号。此操作可能挤下平板登录，保留当前对局。")
                    Text("4. 启动前核对公会和难度。默认保留进行中的对局。仅当愿意放弃它时勾选允许重刷。战败重试耗尽后暂停，仅通关计数。")
                }
                Text("请保持游戏在前台。遇到登录或验证提示请在平板上处理。画面执行阶段可暂停，⌘. 可停止。断线后请重新启动任务。")
                HStack{Spacer();Button("知道了"){showHelp=false}.keyboardShortcut(.defaultAction)}
            }.padding(26).frame(width:460)
        }
    }
    var account:some View{
        Panel(title:"渠道账号",icon:"person.crop.circle"){
            VStack(alignment:.leading,spacing:8){
                TextField("渠道 UID",text:$m.config.uid)
                HStack{
                    Button {
                        focused=false
                        do {try m.pasteToken()} catch {loginError=error.localizedDescription}
                    } label:{Label("原样粘贴 Token",systemImage:"doc.on.clipboard")}
                    .help("仅在点击时读取剪贴板文本，完整保留空格、换行和符号。不会自动登录。")
                    if !m.secret.isEmpty {
                        Button("清除输入"){m.clearToken()}.buttonStyle(.link)
                    }
                }
                if !m.pasted {
                    SecureField(m.known ? "留空沿用已保存的密钥":"手动输入单行 Token",text:$m.secret)
                        .autocorrectionDisabled()
                }
                Text(m.accountInput.tokenSummary).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
            }.textFieldStyle(.roundedBorder).focused($focused)
            if let issue=m.loginIssue {
                Label(issue,systemImage:"exclamationmark.circle").font(.caption).foregroundStyle(.orange)

            } else {
                Text("长串或多行请用原样粘贴。确认后将完整提交至游戏服。").font(.caption).foregroundStyle(.secondary)
            }
            HStack{
                Button("登录并读取"){
                    focused=false
                    if let issue=m.loginIssue {loginError=issue}
                    else {loginConfirm=true}
                }.disabled(m.serial.isEmpty)
                Text("本机加密保存 · 不开局").font(.caption).foregroundStyle(.secondary)
            }
            Toggle("本次批量允许放弃已有对局",isOn:$m.replace)
                .help("默认关闭。仅在愿意放弃现有进度并重新筛图时开启。")
        }
    }
    var guildPanel:some View {
        Panel(title:"公会与通关次数",icon:"flag"){
            Grid(horizontalSpacing:16,verticalSpacing:8){
                ForEach(0..<5,id:\.self){ row in
                    GridRow{
                        ForEach([row,row+5],id:\.self){i in
                            HStack(spacing:4){
                                Text(guilds[i]).lineLimit(1).font(.system(size:12))
                                Spacer(minLength:0)
                                TextField("0",value:$m.config.counts[i],format:.number.grouping(.never)).multilineTextAlignment(.center).textFieldStyle(.roundedBorder).frame(width:39).focused($focused)
                                Stepper("",value:$m.config.counts[i],in:0...999).labelsHidden().controlSize(.small)
                            }
                        }
                    }
                }
            }
            HStack{Text("0 次跳过  ·  通关 \(m.config.total) 次").foregroundStyle(.secondary);Spacer()
                Button("全部 1 次"){m.config.counts=Array(repeating:1,count:10)}
                Button("清空"){m.config.counts=Array(repeating:0,count:10)}
            }.controlSize(.small)
            if !m.config.visual {
                Picker("限次续跑",selection:$m.trialLimit){
                    ForEach(1...3,id:\.self){n in Text("\(n) 次").tag(n)}
                }.pickerStyle(.segmented).help("只用于「核验续跑」中的限次选项，不改变批次目标")
                Toggle("本次限次续跑允许普通战、EX 战重试耗尽后重刷",isOn:$m.retryNonBoss)
                    .font(.caption).help("仅本次限次续跑，核对同局同节点后重开，首领战失败仍暂停")
            }
        }
    }
    var visualSettings:some View {
        Panel(title:"刷开局",icon:"map"){
            Picker("挑战难度",selection:$m.config.difficulty){
                ForEach(1...5,id:\.self){Text(String($0)).tag($0)}
            }.pickerStyle(.segmented)
            Picker("第一区中段",selection:$m.config.filter){
                Text("不筛选，直接探索").tag(0)
                Text("至少 1 个连结").tag(1)
                Text("至少 2 个连结").tag(2)
                Text("至少 2 个事件").tag(3)
                Text("至少 3 个事件").tag(4)
            }
            if m.config.filter != 0 {
                Stepper("每局最多开局 \(m.config.limit) 次",value:$m.config.limit,in:1...100)
                Text("只统计向右滑动一次后可见的节点。仅在明确返票时撤退。达到上限会保留最后一局并暂停。").font(.caption).foregroundStyle(.secondary)
            }else{
                Text("选择连结或事件数量即可开启自动重刷。").font(.caption).foregroundStyle(.secondary)
            }
        }
    }
    var settings:some View {
        Panel(title:"刷开局",icon:"map"){
            Picker("挑战难度",selection:$m.config.difficulty){ForEach(1...5,id:\.self){ Text(String($0)).tag($0) }}.pickerStyle(.segmented)
            Picker("路线",selection:$m.config.route){
                Text("官方高分路线").tag("score")
                Text("加权快筛 · 全图差值").tag("weighted")
                Text("经典模板 · 完美开局").tag("classic")
                Text("高价值路线").tag("value")
            }
            if m.config.route == "value"{
                Stepper("每区允许少拿 \(m.config.allowance) 格",value:$m.config.allowance,in:0...3)
            }
            if m.config.route == "weighted" {
                Picker("允许差值",selection:$m.config.gap){
                    Text("0").tag(0);Text("50").tag(1);Text("200").tag(2);Text("500").tag(3)
                }.pickerStyle(.segmented)
                Text("按全图节点权重筛选。差值越小，要求越高，可能需要更多次重开。").font(.caption).foregroundStyle(.secondary)
            }
            HStack{
                Text("筛图上限");TextField("100",value:$m.config.attempts,format:.number.grouping(.never)).frame(width:52)
                Spacer()
                Text("目标分数");TextField("0",value:$m.config.target,format:.number.grouping(.never)).frame(width:80)
            }.textFieldStyle(.roundedBorder).focused($focused)
            Text("每局 1–800 次，分数填 0 表示不限，上限 200000。").font(.caption).foregroundStyle(.secondary)
            HStack {
                Button("加权快筛 · 差值 200"){m.config.route="weighted";m.config.gap=2;m.config.target=0}
                Button("冲 5 万分"){m.config.route="score";m.config.difficulty=5;m.config.target=50000}
            }
            if m.config.target>0 {
                Toggle("严格概率筛图",isOn:$m.config.strict)
                if m.config.target==50000 {
                    Picker("五区保局",selection:$m.config.fifthPercent){
                        Text("关闭").tag(0)
                        ForEach([30,50,70],id:\.self){p in Text("≥\(p)%").tag(p)}
                    }.pickerStyle(.segmented)
                    if m.config.fifthPercent>0 {
                        Text("第五区因分数将撤退时，若达到 49,000 分的概率 ≥\(m.config.fifthPercent)%，本局继续至结算。").font(.caption).foregroundStyle(.secondary)
                    }
                }
                Text(m.config.strict ? "原版会结合预估达标概率筛选，可能增加计算和重开次数。" : "原版按路线分数上限筛选。").font(.caption).foregroundStyle(.secondary)
                Text("追分可能在途中撤退重刷，增加用时。目标分数不保证达成。").font(.caption).foregroundStyle(.orange)
            }
            if m.config.route != "value" {
                Picker("三区和五区第 3 格",selection:$m.config.third){
                    Text("遗物或事件").tag("EITHER")
                    Text("仅遗物").tag("RELIC")
                    Text("仅事件").tag("EVENT")
                }
            }
            Toggle("三区只选厄勒克特拉夫人、冰霜魔狼",isOn:$m.config.easyThird)
            Toggle("五区只选愤怒巨龙、炸脖龙、究极守护者",isOn:$m.config.easy)
            Button("套用 AutoPCR 完美开局偏好"){
                m.config.route="classic";m.config.difficulty=5;m.config.third="EITHER"
                m.config.easyThird=false;m.config.easy=false;m.config.target=0
                m.config.counts=Config().counts
            }
            Text("仅计通关。战斗重试耗尽后暂停保局。").font(.caption).foregroundStyle(.secondary)
        }
    }
    var preview:some View {
        Panel(title:"平板画面",icon:"ipad.landscape"){
            Color(red:0.075,green:0.12,blue:0.20).frame(maxWidth:.infinity,minHeight:174,idealHeight:303,maxHeight:370,alignment:.center).layoutPriority(1)
                .overlay{
                    if let image=m.image{
                        Image(nsImage:image).resizable().scaledToFit()
                    }else{
                        VStack(spacing:10){
                            Image(systemName:"ipad.landscape").font(.system(size:32))
                            Text(m.busy ? "正在获取游戏画面":"点击「只读识别」检查当前画面").font(.headline)
                            Text(m.config.visual ? "原生横屏 2880 × 1800   ·   Mac 本地识别":"2880 × 1800   →   1920 × 1080   ·   仅在 Mac 换算").font(.caption).opacity(0.72)
                        }.foregroundStyle(.white)
                    }
                }.clipShape(RoundedRectangle(cornerRadius:9))
            HStack{Text(m.status).fontWeight(.semibold);Spacer()
                if !m.isDry && !m.reading {
                    Text("\(m.done) / \(m.resuming && m.config.visual ? 1:m.config.total) 局").monospacedDigit()
                }
            }
            Text(m.info).foregroundStyle(.secondary).lineLimit(2).frame(maxWidth:.infinity,alignment:.leading)
        }
    }
    var activity:some View{
        Panel(title:"运行日志",icon:"list.bullet.rectangle"){
            ScrollViewReader {proxy in
                ScrollView{
                    LazyVStack(alignment:.leading,spacing:7){
                        if m.lines.isEmpty{Text(m.config.visual ? "免密模式仅使用 USB 截图和触控。":"首次连接会校验安装包，可能需要几分钟。").foregroundStyle(.secondary)}
                        ForEach(m.lines){entry in
                            Text(entry.text).textSelection(.enabled)
                        }
                    }.frame(maxWidth:.infinity,alignment:.leading).font(.system(size:12,design:.monospaced))
                }.frame(minHeight:70).onChange(of:m.lines.last?.id){_,id in if let id {proxy.scrollTo(id,anchor:.bottom)}}
            }
            HStack {Spacer();Button("打开数据目录"){try? FileManager.default.createDirectory(at:store,withIntermediateDirectories:true);NSWorkspace.shared.open(store)}.buttonStyle(.link)}
        }
    }
}
class Delegate:NSObject,NSApplicationDelegate{
    func applicationShouldTerminateAfterLastWindowClosed(_ sender:NSApplication)->Bool{true}
}
@main struct DawnApp:App{
    @NSApplicationDelegateAdaptor(Delegate.self) var delegate
    @StateObject private var model=Model()
    var body:some Scene {
        Window("黎明界助手",id:"dawn"){
            Home(m:model).onReceive(NotificationCenter.default.publisher(for:NSApplication.willTerminateNotification)){_ in model.stop()}
        }.defaultSize(width:1000,height:818).windowResizability(.contentMinSize)
    }
}
