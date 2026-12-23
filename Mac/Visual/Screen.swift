import Foundation
import Vision
import ImageIO

struct Issue: LocalizedError {
    let message:String
    init(_ reason:String){message=reason}
    var errorDescription:String? {message}
}

struct Word {
    let x,y:Int
    let text:String
}

func loadImage(_ file:String) throws -> CGImage {
    guard let s=CGImageSourceCreateWithURL(URL(fileURLWithPath:file) as CFURL,nil),
          let image=CGImageSourceCreateImageAtIndex(s,0,nil) else {throw Issue("无法打开图片")}
    return image
}

func bitmap(_ image:CGImage,_ width:Int,_ height:Int) -> CGContext {
    let ctx=CGContext(data:nil,width:width,height:height,bitsPerComponent:8,bytesPerRow:width*4,
        space:CGColorSpaceCreateDeviceRGB(),bitmapInfo:CGImageAlphaInfo.noneSkipLast.rawValue)!
    ctx.interpolationQuality = .high
    ctx.draw(image,in:CGRect(x:0,y:0,width:width,height:height))
    return ctx
}

func encode(_ image:CGImage, png:Bool=false) -> Data {
    let out=NSMutableData()
    let dst=CGImageDestinationCreateWithData(out,(png ? "public.png":"public.jpeg") as CFString,1,nil)!
    CGImageDestinationAddImage(dst,image,[kCGImageDestinationLossyCompressionQuality:0.72] as CFDictionary)
    CGImageDestinationFinalize(dst)
    return out as Data
}

// Coordinates are relative to the entire landscape screen, including the extra tablet height.
struct Screen {
    var words=[Word]()
    var pixels=[UInt8]()
    init(_ image:CGImage) throws {
        let ctx=bitmap(image,960,600)
        pixels=Array(UnsafeBufferPointer(start:ctx.data!.assumingMemoryBound(to:UInt8.self),count:960*600*4))
        let request=VNRecognizeTextRequest()
        request.recognitionLanguages=["zh-Hans","en-US"]
        request.usesLanguageCorrection=false
        request.recognitionLevel = .accurate
        request.minimumTextHeight=0.013
        try VNImageRequestHandler(cgImage:image).perform([request])
        for o in request.results ?? [] {
            guard let t=o.topCandidates(1).first else {continue}
            words.append(Word(x:Int(o.boundingBox.midX*960),y:Int((1-o.boundingBox.midY)*600),
                              text:t.string.replacingOccurrences(of:" ",with:"")))
        }
    }
    init(_ items:[Word]) { words=items; pixels=[UInt8](repeating:0,count:960*600*4) }
    func find(_ name:String,_ y:ClosedRange<Int> = 0...599,_ x:ClosedRange<Int> = 0...959)->Word? {
        words.first{ y.contains($0.y) && x.contains($0.x) && $0.text.contains(name) }
    }
    func has(_ name:String)->Bool {find(name) != nil}
    func rgb(_ x:Int,_ y:Int)->(Int,Int,Int){
        let i=(min(599,max(y,0))*960+min(959,max(x,0)))*4
        return (Int(pixels[i]),Int(pixels[i+1]),Int(pixels[i+2]))
    }
    func blue(_ x:Int,_ y:Int)->Bool {
        let (r,g,b)=rgb(x,y)
        return b>195 && b-r>65 && g>95
    }
    func bright(_ x:Int,_ y:Int)->Bool {
        let (r,g,b)=rgb(x,y)
        return r>200 && g>200 && b>200
    }
}

extension Screen {
    var joining: Bool {
        guard words.count<=6 else{return false}
        let name=words.contains(where:{(435...507).contains($0.y) && (680...870).contains($0.x)})
        if !name {
            let frame=[(638,451),(647,480),(703,513)].filter{x,y in
                let (r,g,b)=rgb(x,y)
                return g>144 && b>179 && b-r>65
            }
            guard frame.count>=2 && [(774,442),(894,479),(781,513)].allSatisfy({x,y in
                let (r,g,b)=rgb(x,y)
                return b>90 && b-r>49 && b-g>63
            }) else{return false}
        }
        var light=0,dark=0
        for y in stride(from:425,through:517,by:3){
            for x in stride(from:615,through:932,by:3){
                let (r,g,b)=rgb(x,y)
                if b>168 && b-r>70 && b-g>45 {light+=1}
                if b>85 && r<80 && g<65 && b-r>60 {dark+=1}
            }
        }
        return light>390 && dark>420
    }
}

extension Screen {
    var summary:String {
        if has("结束确认") {return "结束确认 · 请核对是否返还通行证"}
        if has("公会选择确认") {return "公会选择确认"}
        if has("同行的公会") {return "选择同行公会"}
        if has("角色选择") {return "初始角色选择"}
        if has("遗物图鉴") && has("报酬一览") {return "黎明界主页"}
        if has("移动目标确认") {return "地图移动确认"}
        if has("队伍编组") {return "战斗编组"}
        if has("查看地图") && has("挑战") {return "战斗挑战"}
        if has("RESULT") || has("分数明细") {return "对局结算"}
        if has("下一步") {return "战斗结果"}
        if has("角色加入") || joining {return "角色加入"}
        if has("触发事件") {return "迷宫事件"}
        if has("还剩") && has("选择") {return "选择奖励"}
        if has("商店") && has("阿尔法金币") {return "迷宫商店"}
        if mapVisible {return "迷宫地图"}
        if has("自动") || has("立即") {return "战斗中"}
        return "画面已连接 · 等待可识别的迷宫页面"
    }
}

extension Screen {
    var clearResult:Bool {
        guard has("分数明细") || has("踏破分数"),
              let boss=find("首领",360...460,550...650),
              words.contains(where:{abs($0.y-boss.y)<18 && $0.x>739 && Int($0.text.filter{$0.isNumber}) ?? 0 > 0}) else{return false}
        return words.contains{(170...310).contains($0.x) && (64...186).contains($0.y) && $0.text.uppercased()=="CLEAR"}
    }
}

extension Screen {
    var ongoing:Bool {
        if find("挑战中",277...319,512...665) != nil {return true}
        var pink=0
        for y in stride(from:296,through:313,by:2) {
            for x in stride(from:559,through:615,by:2) {
                let (r,g,b)=rgb(x,y)
                if r>215 && r-g>92 && b>85 && b<192 {pink+=1}
            }
        }
        return pink>90
    }
}
