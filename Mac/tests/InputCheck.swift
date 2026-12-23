import Foundation

@main struct InputCheck {
    static func main() {
        let unit=" \t\u{FEFF}xY+9/= %#|\\\"中文😀e\u{301}\u{200b}\r\n"
        let exact=String(repeating:unit,count:4096)
        let pasted=ChannelInput(uid:"  12345\n",token:exact,saved:"")
        precondition(pasted.issue==nil && pasted.token.utf8.elementsEqual(exact.utf8) && pasted.uid=="12345")
        if CommandLine.arguments.contains("--fixture"){
            let key=Data(repeating:0,count:32)
            let initial=ChannelInput(uid:"12345",token:"test-local",saved:"")
            let reuse=ChannelInput(uid:"12345",token:"",saved:"12345")
            for item in [initial,pasted,reuse] { FileHandle.standardOutput.write(item.payload(key:key)) }
            return
        }
        precondition(ChannelInput(uid:"alpha-9",token:"ok",saved:"").issue==nil)
        for value in ["a b","\ta\nb\r\n","a\u{200b}b",String(repeating:"x",count:513)] {
            let input=ChannelInput(uid:"123",token:value,saved:"")
            precondition(input.issue==nil && input.token.utf8.elementsEqual(value.utf8))
        }
        precondition(ChannelInput(uid:"123",token:"",saved:"123").issue==nil)
        precondition(ChannelInput(uid:"123",token:" ",saved:"123").issue != nil)
        precondition(ChannelInput(uid:"124",token:"",saved:"123").issue != nil)
        var config=Config()
        precondition(config.route=="score" && config.scoreGate=="ceiling")
        config.route="weighted"
        precondition(config.args[2]=="2" && config.readArgs[2]=="2")
        config.gap=3
        config.strict=true
        precondition(config.scoreGate=="ceiling")
        config.target=50000
        precondition(config.scoreGate=="probability" && config.args[2]=="3")
        config.route="score"
        precondition(config.args[2]=="0" && config.args[4]=="50000")
        config.counts=Array(repeating:0,count:10)
        config.attempts=2000
        config.target = -1
        precondition(config.batchIssue != nil)
        precondition(config.readArgs[3...6].elementsEqual(["1","0","CLEARS","0,0,1,0,0,0,0,0,0,0"]))
        precondition(config.total==0 && config.attempts==2000 && config.target == -1)
        print("登录输入测试通过 · 首尾空白、内部空白、已保存账号、筛图参数与局数隔离")
    }
}
