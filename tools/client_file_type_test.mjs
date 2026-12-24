// Checks that the web client gives a received file only a type that cannot run script on its own origin.
// Usage: node tools/client_file_type_test.mjs
import { readFileSync } from "node:fs";
import vm from "node:vm";

const html = readFileSync(new URL("../maarse-client/index.html", import.meta.url), "utf8").replace(/\r\n/g, "\n");
const code = html.match(/const SAFE_FILE_TYPES = [\s\S]*?\nfunction safeFileType\([\s\S]*?\n}\n/);
if (!code) throw new Error("safeFileType not found in index.html");
const safe = vm.runInNewContext(code[0] + "safeFileType");

const errors = [];
for (const type of ["text/html", "image/svg+xml", "application/xhtml+xml", "text/xml", "application/xml", "application/javascript",
  "application/pdf", "image/png;x=1", "text/html; charset=utf-8", "", undefined]) {
  if (safe(type) !== "application/octet-stream") errors.push(`${type} keeps its type`);
}
for (const type of ["image/png", "image/jpeg", "audio/x-codec2", "application/x-maarse-msr", "video/mp4"]) {
  if (safe(type) !== type) errors.push(`${type} became ${safe(type)}`);
}
if (safe("IMAGE/PNG") !== "image/png") errors.push("upper case is not read");
// Every blob made of a received file goes through the function.
for (const bad of ["{ type: m.mime ||", "createObjectURL(await r.blob());\n    m.text", "new Blob([buf], { type: m.mime }));\n    nextPicture"]) {
  if (html.includes(bad)) errors.push(`the sender's type is used: ${bad}`);
}
if (errors.length) { console.error(errors.join("\n")); process.exit(1); }
console.log("OK  a received file cannot run script on the web client's origin");
