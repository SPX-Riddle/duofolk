package service

import (
	"encoding/xml"
	"io"
	"strings"
	"testing"
)

func TestWindowsTaskHasCurrentUserAndRestartPolicy(t *testing.T) {
	m := Manager{Executable: `C:\Program Files\duofolk\duofolk.exe`}
	b, err := m.definition([]string{"service", "run", "--home", `C:\Users\test user\duofolk`}, true)
	if err != nil {
		t.Fatal(err)
	}
	decoder := xml.NewDecoder(strings.NewReader(string(b)))
	for {
		_, err = decoder.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			t.Fatal(err)
		}
	}
	for _, value := range []string{"InteractiveToken", "LeastPrivilege", "PT1M", "LogonTrigger", "--home"} {
		if !strings.Contains(string(b), value) {
			t.Fatal(value)
		}
	}
}
