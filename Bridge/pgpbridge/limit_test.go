package pgpbridge

import (
	"bytes"
	"testing"
)

// A few kilobytes that unpack to 20 MB: refused, while honest messages of the same size are read.
func TestDecompressionLimit(t *testing.T) {
	alice, _ := GenerateKey("-")
	bob, _ := GenerateKey("-")
	alicePub, _ := PublicKey(alice)
	bobKey, _ := parsePrivate(bob)
	aliceKey, _ := parsePrivate(alice)
	big := make([]byte, 20<<20)
	enc, err := pgp.Encryption().Recipient(bobKey).SigningKey(aliceKey).Compress().New()
	if err != nil {
		t.Fatal(err)
	}
	msg, err := enc.Encrypt(big)
	if err != nil {
		t.Fatal(err)
	}
	bomb := msg.Bytes()
	if len(bomb) > 200_000 {
		t.Fatalf("not compressed: %d", len(bomb))
	}
	if _, err := DecryptAndVerifyLimited(bomb, bob, alicePub, 1<<20); err == nil {
		t.Fatal("a compression bomb was unpacked")
	}
	if out, err := DecryptAndVerifyLimited(bomb, bob, alicePub, 21<<20); err != nil || !bytes.Equal(out, big) {
		t.Fatalf("within the limit: %v", err)
	}
	locked, err := passphrasePGP.Encryption().Password([]byte("p")).Compress().New()
	if err != nil {
		t.Fatal(err)
	}
	msg, err = locked.Encrypt(big)
	if err != nil {
		t.Fatal(err)
	}
	if _, err := DecryptWithPassphraseLimited(msg.Bytes(), []byte("p"), 1<<20); err == nil {
		t.Fatal("a compression bomb was unpacked")
	}
	plain, _ := EncryptWithPassphrase([]byte("hi"), []byte("p"))
	if out, err := DecryptWithPassphraseLimited(plain, []byte("p"), 1<<20); err != nil || string(out) != "hi" {
		t.Fatalf("passphrase: %v", err)
	}
}
