// SPDX-License-Identifier: GPL-3.0-or-later

package main

import (
	"os"
	"path/filepath"
	"testing"

	apfs "github.com/blacktop/go-apfs"
	"github.com/blacktop/go-apfs/types"
)

func TestMinimalInstallFilter(t *testing.T) {
	filter := installEntriesFor(true, iosCacheDir, true)

	rootEntries := []apfs.Entry{
		{Name: ".file", Type: uint16(types.DT_REG)},
		{Name: "Applications", Type: uint16(types.DT_DIR)},
		{Name: "Developer", Type: uint16(types.DT_DIR)},
		{Name: "System", Type: uint16(types.DT_DIR)},
		{Name: "usr", Type: uint16(types.DT_DIR)},
	}
	gotRoot := filter("", rootEntries)
	if len(gotRoot) != 2 || gotRoot[0].Name != "System" || gotRoot[1].Name != "usr" {
		t.Fatalf("unexpected minimal root entries: %+v", gotRoot)
	}

	sysLib := []apfs.Entry{
		{Name: "Wallpaper", Type: uint16(types.DT_DIR)},
		{Name: "VoiceServices", Type: uint16(types.DT_DIR)},
		{Name: "Frameworks", Type: uint16(types.DT_DIR)},
		{Name: "CoreServices", Type: uint16(types.DT_DIR)},
	}
	gotSys := filter("System/Library", sysLib)
	if len(gotSys) != 2 || gotSys[0].Name != "Frameworks" || gotSys[1].Name != "CoreServices" {
		t.Fatalf("unexpected minimal System/Library entries: %+v", gotSys)
	}

	lprojs := []apfs.Entry{
		{Name: "en.lproj", Type: uint16(types.DT_DIR)},
		{Name: "ru.lproj", Type: uint16(types.DT_DIR)},
		{Name: "fr.lproj", Type: uint16(types.DT_DIR)},
		{Name: "ja.lproj", Type: uint16(types.DT_DIR)},
	}
	gotLoc := filter("System/Library/Frameworks/UIKit.framework", lprojs)
	if len(gotLoc) != 2 || gotLoc[0].Name != "en.lproj" || gotLoc[1].Name != "ru.lproj" {
		t.Fatalf("unexpected minimal lproj entries: %+v", gotLoc)
	}
}

func TestContainerLaunchdProfileAndKioskHost(t *testing.T) {
	doc := map[string]any{
		"LaunchDaemons": map[string]any{
			"/System/Library/LaunchDaemons/com.apple.SpringBoard.plist": map[string]any{
				"Label":     "com.apple.SpringBoard",
				"RunAtLoad": true,
			},
			"/System/Library/LaunchDaemons/com.apple.backboardd.plist": map[string]any{
				"Label":     "com.apple.backboardd",
				"RunAtLoad": true,
			},
			"/System/Library/LaunchDaemons/com.apple.cloudd.plist": map[string]any{
				"Label":     "com.apple.cloudd",
				"RunAtLoad": true,
			},
		},
		"AppExtensions": map[string]any{
			"com.apple.widget": map[string]any{"Label": "com.apple.widget"},
		},
	}

	pruneLaunchdDocWithProfile(doc, false, profileContainer)

	lds := doc["LaunchDaemons"].(map[string]any)
	if _, hasSB := lds["/System/Library/LaunchDaemons/com.apple.SpringBoard.plist"]; hasSB {
		t.Fatalf("SpringBoard should be stripped in container profile")
	}
	if _, hasCloud := lds["/System/Library/LaunchDaemons/com.apple.cloudd.plist"]; hasCloud {
		t.Fatalf("cloudd should be stripped in container profile")
	}
	if _, hasBB := lds["/System/Library/LaunchDaemons/com.apple.backboardd.plist"]; !hasBB {
		t.Fatalf("backboardd must be preserved in container profile")
	}
	appex := doc["AppExtensions"].(map[string]any)
	if len(appex) != 0 {
		t.Fatalf("AppExtensions should be empty in container profile, got %d", len(appex))
	}

	root := t.TempDir()
	kioskBin := filepath.Join(root, "usr/libexec/idroid-kioskhost")
	if err := os.MkdirAll(filepath.Dir(kioskBin), 0o755); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(kioskBin, []byte("stub"), 0o755); err != nil {
		t.Fatal(err)
	}
	if !ownJobs(root, lds) {
		t.Fatalf("ownJobs should register dev.machbox.kioskhost when binary exists")
	}
	if _, ok := lds[kioskHostJobKey]; !ok {
		t.Fatalf("expected %s in LaunchDaemons", kioskHostJobKey)
	}
}
