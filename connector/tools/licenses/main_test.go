package main

import "testing"

func TestPermissiveLicenseRecognitionIncludesISC(t *testing.T) {
	for _, item := range []struct {
		text string
		want bool
	}{
		{"Permission is hereby granted, free of charge", true},
		{"Apache License\nVersion 2.0", true},
		{"Redistribution and use in source and binary forms", true},
		{"Permission to use, copy, modify, and distribute this software for any\npurpose with or without fee is hereby granted\nTHE SOFTWARE IS PROVIDED \"AS IS\" AND THE AUTHOR DISCLAIMS ALL WARRANTIES", true},
		{"GNU GENERAL PUBLIC LICENSE Version 3", false},
		{"All rights reserved", false},
	} {
		if permissiveLicense(item.text) != item.want {
			t.Fatal(item.text)
		}
	}
}
