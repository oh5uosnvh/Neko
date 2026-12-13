package libcore

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestHTTPRequestCancelBeforeExecute(t *testing.T) {
	client := NewHttpClient()
	defer client.Close()
	request := client.NewRequest()
	request.Cancel()
	response, err := request.Execute()
	if response != nil || !errors.Is(err, context.Canceled) {
		t.Fatalf("cancelled request returned (%v, %v)", response, err)
	}
}

func TestHTTPRequestCancelWhileReadingBody(t *testing.T) {
	disconnected := make(chan struct{})
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte("partial"))
		w.(http.Flusher).Flush()
		<-r.Context().Done()
		close(disconnected)
	}))
	defer server.Close()
	client := NewHttpClient()
	defer client.Close()
	request := client.NewRequest()
	defer request.Cancel()
	if err := request.SetURL(server.URL); err != nil {
		t.Fatal(err)
	}
	response, err := request.Execute()
	if err != nil {
		t.Fatal(err)
	}
	done := make(chan error, 1)
	go func() {
		_, err := response.GetContentWithLimit(1024)
		done <- err
	}()
	request.Cancel()
	select {
	case err := <-done:
		if err == nil {
			t.Fatal("cancelled body read unexpectedly succeeded")
		}
	case <-time.After(2 * time.Second):
		t.Fatal("body read remained blocked after request cancellation")
	}
	select {
	case <-disconnected:
	case <-time.After(2 * time.Second):
		t.Fatal("server did not observe the request disconnect")
	}
}
