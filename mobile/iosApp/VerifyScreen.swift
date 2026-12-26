import Foundation
import Vision

let imageURL = URL(fileURLWithPath: CommandLine.arguments[1])
let request = VNRecognizeTextRequest()
request.recognitionLevel = .accurate
request.recognitionLanguages = ["en-US"]
try VNImageRequestHandler(url: imageURL, options: [:]).perform([request])

let lines = (request.results ?? []).compactMap { $0.topCandidates(1).first?.string }
let text = lines.joined(separator: " ").lowercased()
print("Simulator text: \(text)")
for phrase in ["english speaking", "ready on ios"] {
    guard text.contains(phrase) else {
        print("Missing expected text: \(phrase)")
        exit(1)
    }
}
