import Foundation

struct Shop {
    var attempted=Set<Int>()
    var pending:Int?
    var spent=0
    var allowed=true
    var closing=false

    mutating func decide(_ s:Screen)->Action? {
        if s.has("购买确认") {
            guard let x=pending, !closing,allowed,
                  s.find("持有阿尔法金币",354...445,245...432) != nil,
                  let cost=s.find("消耗阿尔法金币",110...180,340...621),
                  let amount=Int(cost.text.filter{$0.isNumber}),(1...4500).contains(amount),
                  let balance=s.words.first(where:{(364...440).contains($0.y) && (478...557).contains($0.x)}),
                  let gold=Int(balance.text.filter{$0.isNumber}),gold>=amount,
                  spent+amount<=13500,
                  let yes=s.find("确认",423...510,535...654),s.blue(yes.x-45,yes.y),
                  s.has("购买以下道具"),!s.has("通行证") else {
                if pending != nil,let no=s.find("取消",423...510,309...410) {
                    pending=nil
                    return tap("无法核对金币金额，取消购买",no)
                }
                return pause("请核对商店购买提示，助手已暂停")
            }
            pending=nil;spent+=amount
            return tap("购买第 \(x+1) 件遗物 · \(amount) 阿尔法金币",yes)
        }
        if s.has("购买了") && (s.has("购买完") || s.has("购买成功") || s.has("消耗")) {
            if let ok=s.find("确认",315...465,408...552) ?? s.find("关闭",315...465,408...552){
                return tap("关闭购买结果",ok)
            }
        }
        if s.has("商店确认"),s.has("无法再次进入"),let ok=s.find("确认",365...445,530...650) {
            let gold=allowed
            self=Shop();allowed=gold
            return tap("确认离开商店",ok)
        }
        guard s.has("可使用阿尔法金币"),s.find("商店",20...100,385...575) != nil,
              let close=s.find("关闭",450...560,725...900) else{return nil}
        if allowed && !closing && s.has("持有阿尔法金币") {
            if pending != nil {return wait("等待购买确认",2)}
            let buttons=s.words.filter{$0.text=="购买" && (262...317).contains($0.y) && s.blue($0.x-43,$0.y)}
            let gold=s.words.filter{(622...724).contains($0.x) && (488...554).contains($0.y)}.compactMap{Int($0.text.filter{$0.isNumber})}.max() ?? 0
            var best=0,button:Word?,index=0
            for b in buttons {
                let i=(b.x-35)/286
                if attempted.contains(i) || !(0...2).contains(i) {continue}
                let nearby=s.words.filter{abs($0.x-b.x+45)<113 && (130...265).contains($0.y)}
                let text=nearby.map{$0.text}.joined()
                let score=Int(markScore(text))
                if score>best && gold>=1000 {
                    best=score;index=i;button=b
                }
            }
            if let b=button {
                attempted.insert(index);pending=index
                return tap("核对遗物价格和局内金币",b)
            }
        }
        closing=true
        return tap("离开商店",close)
    }
}
