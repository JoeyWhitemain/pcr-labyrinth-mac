import Foundation

// Opening slots in the same order as LabyrinthOpeningRosterCatalog, desktop-v2.1.2.
private let starters=[
    [[1075],[1351],[1059]], [[1089],[1088,1002],[1003,1801,1225]],
    [[1025],[1308],[1145]], [[1242],[1339],[1136,1115,1236,1238]],
    [[1091],[1171],[1011]], [[1348],[1344],[1054,1116]], [[1082],[1117],[1138]],
    [[1033],[1026],[1038]], [[1079],[1168],[1251]], [[1056],[1299],[1051]]
]

struct Role: Decodable {
    let id:Int, name,element,role:String, position:Int, phys:Bool
    let quality,single,multi,pBuff,mBuff,pBreak,mBreak,tank,heal:Double
    let icons:[Data]
    var strength:Double {quality + max(single,multi)*0.30 + max(pBuff,mBuff)*22 + max(pBreak,mBreak)*0.14}
}

func normalized(_ raw:[Float])->[Float] {
    let avg=raw.reduce(0,+)/Float(raw.count)
    let centered=raw.map{$0-avg}
    let scale=max(1,sqrt(centered.reduce(Float(0)){$0+$1*$1}/Float(raw.count)))
    return centered.map{$0/scale}
}
struct Strategy {
    static let shared=Strategy()
    let roles:[Role]
    let icons:[(Role,[Float])]
    init(){
        let file=URL(fileURLWithPath:CommandLine.arguments[0]).deletingLastPathComponent().appendingPathComponent("Strategy.json")
        roles=(try? JSONDecoder().decode([Role].self,from:Data(contentsOf:file))) ?? []
        icons=roles.flatMap{role in role.icons.map{(role,normalized($0.map{Float($0)}))}}
    }
    func match(_ a:[Float])->Role? {
        var result:Role?,best:Float=0.47*240
        for (role,b) in icons where b.count==a.count {
            var delta:Float=0
            for i in b.indices {
                delta+=abs(b[i]-a[i])
                if delta>best {break}
            }
            if delta<best {best=delta;result=role}
        }
        return result
    }
    func reward(_ text:String)->Role? {
        func canonical(_ s:String)->String {
            s.replacingOccurrences(of:"凯露",with:"凯留").replacingOccurrences(of:"佩可莉姆",with:"贪吃佩可")
             .replacingOccurrences(of:"伊利亚",with:"伊莉亚").replacingOccurrences(of:"妮侬",with:"妮诺").filter{$0.isLetter || $0.isNumber}
        }
        let key=canonical(text)
        return roles.first{canonical($0.name)==key}
    }
}

extension Screen {
    func identify(_ x:Int,_ y:Int)->Role? {
        guard x>=48 && x<912 && y>=48 && y<552 else{return nil}
        var values=[Float]()
        for j in 2..<10 {
            for i in 1..<11 {
                var r=0,g=0,b=0
                for yy in 0..<8 {
                    let start=((y-48+j*8+yy)*960+x-48+i*8)*4
                    for xx in 0..<8 {
                        let p=start+xx*4
                        r+=Int(pixels[p]);g+=Int(pixels[p+1]);b+=Int(pixels[p+2])
                    }
                }
                values += [Float(r),Float(g),Float(b)]
            }
        }
        return Strategy.shared.match(normalized(values))
    }
    func opening(_ guild:String,_ picked:[Int])->[(Int,Role?)] {
        let index=guilds.firstIndex(of:guild) ?? 2
        let cards=roster.map{i in (i,identify(110+Int((Double(i%8)*105.5).rounded()),220+i/8*105))}
        var ordered=[(Int,Role?)]()
        for slot in starters[index] {
            for id in slot {
                if let match=cards.first(where:{$0.1?.id==id}) {ordered.append(match);break}
            }
        }
        for card in cards.sorted(by:{($0.1?.strength ?? 0)>($1.1?.strength ?? 0)}) {
            if !ordered.contains(where:{$0.0==card.0}) {ordered.append(card)}
        }
        return ordered.filter{!picked.contains($0.0)}
    }
    func rewardChoice(_ buttons:[Word])->Word? {
        func score(_ b:Word)->Double {
            let text=words.filter{abs($0.x-b.x)<124 && (300...446).contains($0.y)}.sorted{$0.y<$1.y}.map{$0.text}.joined()
            if has("连结印记") {
                return ["火属性","暗属性","光属性","风属性","水属性"].enumerated().first(where:{text.contains($0.element)}).map{Double(10-$0.offset)} ?? 0
            }
            if has("角色加入奖励") || has("成为伙伴") {
                let name=words.filter{abs($0.x-b.x)<104 && (364...415).contains($0.y)}.sorted{$0.y<$1.y}.map{$0.text}.joined()
                return Strategy.shared.reward(name)?.strength ?? 50
            }
            return markScore(text)
        }
        return buttons.sorted{$0.x<$1.x}.max{score($0)<score($1)}
    }
}

func markScore(_ text:String)->Double {
    let t=text.replacingOccurrences(of:"＋",with:"+")
    var score:Double=0
    for (mark,value) in [("削弱",20),("强化",16),("加速",14),("暴击",12),("守备",10)] where t.contains(mark) {
        let count=Int(t.components(separatedBy:"当前").last?.drop(while:{!$0.isNumber}).prefix(while:{$0.isNumber}) ?? "") ?? 0
        let gain=t.contains(mark+"+3") ? 3:t.contains(mark+"+2") ? 2:1
        if count>=15 {continue}
        score+=Double(value+gain*8)
        for tier in [4,15] where count<tier && count+gain>=tier {score+=tier==15 ? 60:22}
    }
    if ["造成伤害","防御力下降","攻击力","技能值上升","伤害提高"].contains(where:t.contains) {score+=15}
    return score
}

struct Card {
    let index:Int,role:Role?
    var x:Int {110+Int((Double(index%8)*105.5).rounded())}
}

// Compare five-card combinations against the same physical and magical damage criteria.
// The raw values are relative ratings, not predictions of HP lost.
func teamScore(_ cards:[Card],boss:Bool,variant:Int)->Double {
    var pd=0.0,md=0.0,pu=0.0,mu=0.0,pb=0.0,mb=0.0,quality=0.0,survival=0.0
    var front:Role?, elements=[String:Int]()
    for card in cards {
        guard let r=card.role else {quality+=32;continue}
        let damage=boss ? r.single:r.multi
        if r.phys {pd+=damage} else {md+=damage}
        pu+=r.pBuff;mu+=r.mBuff;pb+=r.pBreak;mb+=r.mBreak
        quality+=r.quality;survival+=min(60,r.heal)
        if r.position<(front?.position ?? 9999) {front=r}
        if !r.element.isEmpty {elements[r.element,default:0]+=1}
    }
    let p=pd*(1+min(2,pu))*(1+min(100,pb)*0.008)
    let m=md*(1+min(2,mu))*(1+min(100,mb)*0.008)
    let bonus=[1.0,1.0,1.08,1.16,1.25,1.75][elements.values.max() ?? 0]
    let tank=front?.tank ?? 0
    let durability=min(80,survival)+tank
    let weight=(variant%2==1 ? 1.4:0.65)
    return (p+m)*bonus*0.36 + quality*0.9 + durability*weight
}

func bestTeam(_ cards:[Card],boss:Bool,variant:Int,exclude:Set<Int>)->[Card] {
    if cards.count<=5 {return cards}
    var best = -Double.infinity,selected=[Card](),roster=[Card]()
    func search(_ start:Int) {
        if roster.count==5 {
            let score=teamScore(roster,boss:boss,variant:variant) - (exclude.isEmpty ? 0:Double(roster.filter{exclude.contains($0.index)}.count)*33)
            if score>best {best=score;selected=roster}
            return
        }
        let end=cards.count-(5-roster.count)
        if start>end {return}
        for i in start...end {
            roster.append(cards[i]);search(i+1);roster.removeLast()
        }
    }
    search(0)
    return selected
}
