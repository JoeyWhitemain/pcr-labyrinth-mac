import Foundation

struct Config: Codable {
    var counts=[0,0,1,0,0,0,0,0,0,0]
    var difficulty=5, allowance=0, attempts=100, target=0
    var high=true, easy=false, clears=true
    var uid=""
    var clearOnly:Bool?
    var originalMode:Bool?
    var preferredRoute:String?
    var weightedGapIndex:Int?
    var strictTarget:Bool?
    var fifthPreference:Int?
    var fifthPercent:Int {
        get { [0,30,50,70].contains(fifthPreference ?? 70) ? (fifthPreference ?? 70) : 70 }
        set { fifthPreference=newValue }
    }
    var strict:Bool {
        get {strictTarget ?? false}
        set {strictTarget=newValue}
    }
    var scoreGate:String {target>0 && strict ? "probability":"ceiling"}
    var gap:Int {
        get {weightedGapIndex ?? 2}
        set {weightedGapIndex=newValue}
    }
    var thirdBlock:String?
    var restrictThird:Bool?
    var route:String {
        get { preferredRoute ?? (high ? "score":"value") }
        set { preferredRoute=newValue }
    }
    var third:String {
        get {thirdBlock ?? "EITHER"}
        set {thirdBlock=newValue}
    }
    var easyThird:Bool {
        get {restrictThird ?? true}
        set {restrictThird=newValue}
    }
    var visualMode:Bool?
    var screeningGoal:Int?
    var screeningLimit:Int?
    var visual:Bool {
        get {visualMode ?? false}
        set {visualMode=newValue}
    }
    var filter:Int {
        get {screeningGoal ?? 0}
        set {screeningGoal=newValue}
    }
    var limit:Int {
        get {screeningLimit ?? 3}
        set {screeningLimit=newValue}
    }
    var total:Int {counts.reduce(0,+)}
    var args:[String] {
        [String(difficulty), route,String(route=="weighted" ? gap : allowance),String(attempts),String(target),
         "CLEARS",counts.map(String.init).joined(separator:","),easy ? "easy":"all",third,easyThird ? "easy":"all"]
    }
}

extension Config {
    var batchIssue:String? {
        guard counts.count==10, counts.allSatisfy({(0...999).contains($0)}) else{return "每个公会的次数应为 0–999"}
        if total==0 {return "批量任务请至少选择一个公会并设置次数"}
        if visual {
            return (1...100).contains(limit) && (0...4).contains(filter) ? nil : "请检查视觉模式的筛选条件和上限"
        }
        if !(1...800).contains(attempts) {return "批量筛图上限应为 1–800 次"}
        if !(0...200000).contains(target) {return "目标分数应为 0–200000"}
        if !(0...3).contains(allowance) {return "每区允许少拿 0–3 格"}
        if route=="weighted" && !(0...3).contains(gap) {return "请选择有效的全图差值"}
        return nil
    }

    // The original route evaluator expects a guild and valid settings even
    // for checkStatus(). Never run a batch or overwrite the editable queue.
    var readArgs:[String] {
        var copy=self
        copy.counts=Array(repeating:0,count:10)
        let guild=counts.prefix(10).firstIndex(where:{$0>0}) ?? 2
        copy.counts[guild]=1
        copy.attempts=1
        if !(0...200000).contains(target) {copy.target=0}
        if !(0...3).contains(allowance) {copy.allowance=0}
        if !(0...3).contains(gap) {copy.gap=2}
        return copy.args
    }
}

struct ChannelInput {
    let uid:String, token:String
    let known:Bool
    static let padding=CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn:"\u{FEFF}\u{200B}"))
    static let forbidden=padding.union(.controlCharacters)
    init(uid:String,token:String,saved:String) {
        self.uid=uid.trimmingCharacters(in:Self.padding)
        self.token=token
        known = !saved.isEmpty && self.uid == saved
    }
    // Unwrapped base64 keeps the private pipe line-delimited. No splitting,
    // trimming, Unicode normalization or URL decoding of the actual token.
    func payload(key:Data)->Data {
        let fields=[key,Data(uid.utf8),Data(token.utf8)].map{$0.base64EncodedString()}
        return Data(("v2 "+fields.joined(separator:" ")+"\n").utf8)
    }
    var tokenSummary:String {
        if token.isEmpty {return known ? "将使用本机已保存的密钥":"请复制完整 Token 后原样粘贴"}
        var parts=["已接收 "+String(token.utf8.count)+" 字节"]
        if token.rangeOfCharacter(from:.newlines) != nil {parts.append("含换行")}
        if token.unicodeScalars.first.map(Self.padding.contains) == true ||
           token.unicodeScalars.last.map(Self.padding.contains) == true {parts.append("含首尾空白")}
        return parts.joined(separator:" · ")
    }
    var issue:String? {
        if uid.isEmpty {return "请输入渠道 UID"}
        if uid.utf16.count>128 {return "渠道 UID 超过 128 个字符，请核对复制范围"}
        if uid.rangeOfCharacter(from:Self.forbidden) != nil {return "渠道 UID 中间含空白或不可见字符，请重新粘贴"}
        if token.isEmpty && !known {return "请粘贴完整的 access_key（Token）"}
        if !token.isEmpty && token.unicodeScalars.allSatisfy(Self.forbidden.contains) {return "Token 全为空白，请重新复制"}
        return nil
    }
}
