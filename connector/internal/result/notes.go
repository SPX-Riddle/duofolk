package result

import "fmt"

// Note names a sentence the connector itself writes into the chat.
type Note string

// Sentences the connector writes into the chat; %s is a file name.
const (
	NoteInvalidPath      Note = "invalidPath"
	NoteTooManyFiles     Note = "tooManyFiles"
	NoteNoUploads        Note = "noUploads"
	NoteUploadFailed     Note = "uploadFailed"
	NoteFileTooLarge     Note = "fileTooLarge"
	NoteFullAttached     Note = "fullAttached"
	NoteFullNoUploads    Note = "fullNoUploads"
	NoteFullTooLarge     Note = "fullTooLarge"
	NoteFullUploadFailed Note = "fullUploadFailed"
	NoteOpenClawGateway  Note = "openclawGateway"
)

var notes = map[string]map[Note]string{
	"en": {
		NoteInvalidPath:      "(attachment failed: invalid absolute path)",
		NoteTooManyFiles:     "(attachment failed: %s, maximum %d files)",
		NoteNoUploads:        "(attachment failed: %s, uploads unavailable)",
		NoteUploadFailed:     "(attachment failed: %s, upload failed)",
		NoteFileTooLarge:     "(attachment failed: %s, file exceeds %s)",
		NoteFullAttached:     "(Full reply attached as reply.md.)",
		NoteFullNoUploads:    "(Reply too long: the full reply cannot be attached because uploads are unavailable.)",
		NoteFullTooLarge:     "(Reply too long: the full reply exceeds %s and cannot be attached.)",
		NoteFullUploadFailed: "(Reply too long: uploading the full reply failed.)",
		NoteOpenClawGateway:  "Check that the OpenClaw Gateway is running, or run `duofolk doctor`.",
	},
	"zh-CN": {
		NoteInvalidPath:      "（附件发送失败：路径不是绝对路径）",
		NoteTooManyFiles:     "（附件发送失败：%s，最多 %d 个文件）",
		NoteNoUploads:        "（附件发送失败：%s，无法上传）",
		NoteUploadFailed:     "（附件发送失败：%s，上传失败）",
		NoteFileTooLarge:     "（附件发送失败：%s，文件超过 %s）",
		NoteFullAttached:     "（内容过长，完整内容见附件 reply.md。）",
		NoteFullNoUploads:    "（内容过长，无法上传完整内容。）",
		NoteFullTooLarge:     "（内容过长，完整内容超过 %s，无法附上。）",
		NoteFullUploadFailed: "（内容过长，完整内容上传失败。）",
		NoteOpenClawGateway:  "请检查 OpenClaw Gateway 是否在运行，或运行 `duofolk doctor` 排查。",
	},
}

// Text returns note in language, falling back to English.
func Text(language string, note Note, args ...any) string {
	format, ok := notes[language][note]
	if !ok {
		format = notes["en"][note]
	}
	if len(args) == 0 {
		return format
	}
	return fmt.Sprintf(format, args...)
}
