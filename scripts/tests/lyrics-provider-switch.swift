// From the repository root on macOS: swift scripts/tests/lyrics-provider-switch.swift
import WebKit

let app = NSApplication.shared
let view = WKWebView(frame: NSRect(x: 0, y: 0, width: 800, height: 500))
let engine = try String(contentsOfFile: "node_modules/@uimaxbai/am-lyrics/dist/src/am-lyrics.js", encoding: .utf8)

let check = """
const player = document.createElement('am-lyrics');
player.fetchLyrics = async () => {};
document.body.append(player);
await player.updateComplete;
const line = (text, timestamp, endtime, lineSynced = false) => ({
    timestamp, endtime, isWordSynced: !lineSynced,
    text: [{text, timestamp, endtime, lineSynced, part: false}]
});
player.availableSources = [
    {source: 'A', lines: [line('Primera', 100, 2400), line('Cantando', 2400, 5400)]},
    {source: 'B', lines: [line('Distinta', 1900, 4400)]},
    {source: 'C', lines: [line('Por frase', 2100, 5000, true)]},
    {source: 'D', lines: [line('Sin tiempo', 0, 0, true)]}
];
player.isLoading = false;
player.currentTime = 3200;
for (const index of [0, 1, 2, 3, 1, 0, 0]) {
    await player.applySourceAtIndex(index);
    await player.updateComplete;
    const root = player.shadowRoot;
    const active = root.querySelectorAll('.lyrics-line.active');
    const plain = root.querySelector('.lyrics-container.is-unsynced');
    const expected = player.availableSources[index].lines.at(-1);
    const element = plain || active[0];
    const syllable = element?.querySelector('.lyrics-syllable');
    if (active.length !== (index === 3 ? 0 : 1) || !!plain !== (index === 3)
        || syllable?.textContent.trim() !== expected.text[0].text) {
        throw Error('Wrong line after selecting ' + expected.text[0].text);
    }
    if (index < 2) {
        const delay = syllable.querySelector('.char')?.style.animationDelay.split(',').at(-1).trim();
        if (delay !== (expected.timestamp - player.currentTime) + 'ms') {
            throw Error('Stale wipe delay ' + delay + ' after selecting ' + expected.text[0].text);
        }
    }
}
return true;
"""

final class Test: NSObject, WKNavigationDelegate {
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        webView.callAsyncJavaScript(engine + "\n" + check, arguments: [:], in: nil, in: .page) { result in
            switch result {
            case .success(let value) where value as? Bool == true:
                print("Provider switch passed")
                exit(0)
            default:
                print(result)
                exit(1)
            }
        }
    }
}
let test = Test()
view.navigationDelegate = test
view.loadHTMLString("<body></body>", baseURL: URL(string: "https://localhost/"))
DispatchQueue.main.asyncAfter(deadline: .now() + 15) { exit(2) }
app.run()
