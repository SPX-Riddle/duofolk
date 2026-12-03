package service

import (
	"strings"
	"testing"
)

func TestSystemdDefinitionPreservesArgumentsAndUserEnvironment(t *testing.T) {
	m := Manager{
		Executable:  "/a folder/100%/duofolk",
		Environment: map[string]string{"PATH": "/bin:/a folder", "HOME": "/home/test", "DUOFOLK_HOME": "/home/test/.duofolk"},
	}
	definition := string(m.definition())
	for _, value := range []string{"100%%", "Restart=on-failure", "RestartSec=10", "KillMode=control-group", "Environment=\"PATH=", "ExecStart=\""} {
		if !strings.Contains(definition, value) {
			t.Fatal(value)
		}
	}
}
