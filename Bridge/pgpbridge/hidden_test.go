package pgpbridge

import (
	"bytes"
	"testing"

	"github.com/ProtonMail/gopenpgp/v3/crypto"
)

func TestHiddenRecipient(t *testing.T) {
	alice, _ := GenerateKey("-")
	bob, _ := GenerateKey("-")
	eve, _ := GenerateKey("-")
	bobPub, _ := PublicKey(bob)
	alicePub, _ := PublicKey(alice)
	sealed, err := EncryptAndSignHidden([]byte("hello"), bobPub, alice)
	if err != nil {
		t.Fatal(err)
	}
	ids, ok := crypto.NewPGPMessage(sealed).EncryptionKeyIDs()
	if !ok || len(ids) != 1 || ids[0] != 0 {
		t.Fatalf("recipient key ID is visible: %v", ids)
	}
	// The same call the iPhone app makes.
	out, err := DecryptAndVerify(sealed, bob, alicePub)
	if err != nil || !bytes.Equal(out, []byte("hello")) {
		t.Fatalf("decrypt: %v", err)
	}
	if _, err := DecryptAndVerify(sealed, eve, alicePub); err == nil {
		t.Fatal("someone else could read it")
	}
}
