// Bumps the Android release version: app.config.js, the generated runtime string,
// CHANGELOG.md, a release commit and an `android-vX.Y.Z` tag. Never pushes or publishes.
//
//   npm run version:bump                 level decided by the commits since the last release
//   npm run version:bump -- patch        or minor / major
//   npm run version:bump -- --dry-run    show what would happen, change nothing
//   npm run version:bump -- --build      also build the release APK afterwards
import fs from "node:fs";
import path from "node:path";
import { execFileSync, spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const CONFIG = path.join(ROOT, "app.config.js");
const CHANGELOG = path.join(ROOT, "CHANGELOG.md");
// android/ is generated and ignored by git, but keeps its own copy of the runtime version.
const STRINGS = path.join(ROOT, "android/app/src/main/res/values/strings.xml");
const LEVELS = ["major", "minor", "patch"];

function fail(message) {
  console.error(message);
  process.exit(1);
}

function git(...args) {
  return execFileSync("git", args, { cwd: ROOT, encoding: "utf8" }).trimEnd();
}

const args = process.argv.slice(2);
const unknown = args.filter((arg) => ![...LEVELS, "--dry-run", "--build"].includes(arg));
if (unknown.length) fail(`Unknown argument: ${unknown.join(" ")}`);
const dryRun = args.includes("--dry-run");

const config = fs.readFileSync(CONFIG, "utf8");
const version = config.match(/^const APP_VERSION = '(\d+)\.(\d+)\.(\d+)';$/m);
const code = config.match(/^const ANDROID_VERSION_CODE = (\d+);$/m);
if (!version || !code) fail("Could not find APP_VERSION / ANDROID_VERSION_CODE in app.config.js.");

// Since the last release tag; before the first one, since versionCode last changed.
const lastTag = git("tag", "--list", "android-v*", "--merged", "HEAD", "--sort=-v:refname").split("\n")[0];
const since = lastTag || git("log", "-1", "--format=%H", "-G^const ANDROID_VERSION_CODE", "--", "app.config.js");
const commits = git("log", "--no-merges", "--format=%s%x1f%b%x1e", since ? `${since}..HEAD` : "HEAD")
  .split("\x1e")
  .map((entry) => entry.trim())
  .filter(Boolean)
  .map((entry) => {
    const [subject, body = ""] = entry.split("\x1f");
    const parsed = subject.match(/^(\w+)(?:\(([^)]*)\))?(!)?:\s*(.+)$/);
    return {
      type: parsed?.[1] ?? "",
      scope: parsed?.[2] ?? "",
      text: parsed?.[4] ?? subject,
      breaking: Boolean(parsed?.[3]) || /^BREAKING CHANGE:/m.test(body),
    };
  })
  .filter((commit) => !(commit.type === "chore" && commit.scope === "release"));
if (!commits.length) fail(`No commits since ${lastTag || "the last version"}: nothing to release.`);

const level =
  args.find((arg) => LEVELS.includes(arg)) ??
  (commits.some((c) => c.breaking) ? "major" : commits.some((c) => c.type === "feat") ? "minor" : "patch");
const [major, minor, patch] = version.slice(1).map(Number);
const nextName = {
  major: `${major + 1}.0.0`,
  minor: `${major}.${minor + 1}.0`,
  patch: `${major}.${minor}.${patch + 1}`,
}[level];
const nextCode = Number(code[1]) + 1;
const tag = `android-v${nextName}`;
if (git("tag", "--list", tag)) fail(`Tag ${tag} already exists.`);

const section = (title, type) => {
  const lines = commits
    .filter((c) => c.type === type)
    .map((c) => `- ${c.scope ? `**${c.scope}:** ` : ""}${c.text}`);
  return lines.length ? `### ${title}\n\n${lines.join("\n")}\n` : "";
};
const today = new Date().toLocaleDateString("en-CA");
const body = [section("Novedades", "feat"), section("Arreglos", "fix"), section("Rendimiento", "perf")]
  .filter(Boolean)
  .join("\n");
const entry = `## ${nextName} (${nextCode}) - ${today}\n\n${body || "Cambios internos.\n"}`;

console.log(`${version.slice(1).join(".")} (${code[1]}) -> ${nextName} (${nextCode})  [${level}, ${commits.length} commits]\n`);
console.log(entry);
if (dryRun) process.exit(0);

// .env holds local secrets and is allowed to differ; it is never part of the release commit.
const dirty = git("status", "--porcelain")
  .split("\n")
  .filter((line) => line && line.slice(3) !== ".env");
if (dirty.length) fail(`Commit or stash these first:\n${dirty.join("\n")}`);

fs.writeFileSync(
  CONFIG,
  config
    .replace(version[0], `const APP_VERSION = '${nextName}';`)
    .replace(code[0], `const ANDROID_VERSION_CODE = ${nextCode};`),
);

if (fs.existsSync(STRINGS)) {
  const strings = fs.readFileSync(STRINGS, "utf8");
  const updated = strings.replace(
    /(<string name="expo_runtime_version">staysound-prod-)[^<]*(<\/string>)/,
    `$1${nextName}-${nextCode}$2`,
  );
  if (updated === strings) console.warn("Warning: expo_runtime_version not updated in strings.xml.");
  fs.writeFileSync(STRINGS, updated);
}

const header = "# Changelog\n\n";
const previous = fs.existsSync(CHANGELOG) ? fs.readFileSync(CHANGELOG, "utf8").replace(header, "") : "";
fs.writeFileSync(CHANGELOG, `${header}${entry}${previous ? `\n${previous}` : ""}`);

git("add", "app.config.js", "CHANGELOG.md");
git("commit", "-m", `chore(release): android ${nextName} (${nextCode})`, "--", "app.config.js", "CHANGELOG.md");
git("tag", "-a", tag, "-m", `StaySound Android ${nextName} (${nextCode})`);
console.log(`Committed and tagged ${tag}. Nothing was pushed; to push: git push --follow-tags`);

if (args.includes("--build")) {
  const build = spawnSync("npm", ["run", "android:build:release"], { cwd: ROOT, stdio: "inherit" });
  process.exit(build.status ?? 1);
}
