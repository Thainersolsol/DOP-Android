// DOP Viewer for Windows and Linux: shows the phone's DOP desktop in a window, over the USB cable.
// This program talks to the phone with ADB and passes picture and input to a page in an Edge or Chrome app window.
// The page is only reachable from this computer, and only with the secret key made for this run.
package main

import (
	"bufio"
	"crypto/rand"
	"crypto/sha1"
	"embed"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strings"
	"sync"
	"time"
)

//go:embed page.html icon.png
var files embed.FS
var adbPath string

func findADB() string {
	name := "adb"
	if runtime.GOOS == "windows" {
		name = "adb.exe"
	}
	if exe, err := os.Executable(); err == nil {
		if real, err := filepath.EvalSymlinks(exe); err == nil {
			exe = real
		}
		for _, p := range []string{filepath.Join(filepath.Dir(exe), "platform-tools", name), filepath.Join(filepath.Dir(exe), name)} {
			if st, err := os.Stat(p); err == nil && !st.IsDir() {
				return p
			}
		}
	}
	if p, err := exec.LookPath("adb"); err == nil {
		return p
	}
	return ""
}

func adb(serial string, args ...string) (string, error) {
	if adbPath == "" {
		return "", errors.New("ADB was not found. Put Google's “platform-tools” folder next to DOP Viewer.")
	}
	if serial != "" {
		args = append([]string{"-s", serial}, args...)
	}
	c := exec.Command(adbPath, args...)
	hide(c)
	out, err := c.CombinedOutput()
	return string(out), err
}

func pickPhone() (string, error) {
	out, err := adb("", "devices", "-l")
	if adbPath == "" {
		return "", err
	}
	var first string
	for _, l := range strings.Split(out, "\n") {
		f := strings.Fields(l)
		if len(f) < 2 || strings.HasPrefix(l, "*") || strings.HasPrefix(l, "List") {
			continue
		}
		switch f[1] {
		case "unauthorized":
			return "", errors.New("Unlock the phone and allow USB debugging for this computer.")
		case "no":
			return "", errors.New("Linux does not allow access to the phone yet. See “Linux” in the read-me file.")
		case "device":
			if strings.Contains(l, "CPH2653") {
				return f[0], nil
			}
			if first == "" {
				first = f[0]
			}
		}
	}
	if first == "" {
		return "", errors.New("No phone found. Connect it with a USB cable, unlock it, and turn on USB debugging.")
	}
	return first, nil
}

// dial connects to DOP on the phone. A nil connection without an error means that DOP is not ready yet.
func dial(serial string, w, h, dpi uint32) (net.Conn, error) {
	out, err := adb(serial, "forward", "tcp:0", "localabstract:dop_viewer")
	port := strings.TrimSpace(out)
	if err != nil {
		return nil, errors.New("The phone connection failed: " + port)
	}
	defer adb(serial, "forward", "--remove", "tcp:"+port)
	c, err := net.DialTimeout("tcp", "127.0.0.1:"+port, 5*time.Second)
	if err != nil {
		return nil, nil
	}
	hello := make([]byte, 16)
	for i, v := range []uint32{0x444F5031, w, h, dpi} {
		binary.BigEndian.PutUint32(hello[i*4:], v)
	}
	c.Write(hello)
	st := make([]byte, 4)
	c.SetReadDeadline(time.Now().Add(15 * time.Second))
	if _, err := io.ReadFull(c, st); err != nil {
		c.Close()
		return nil, nil
	}
	c.SetReadDeadline(time.Time{})
	if binary.BigEndian.Uint32(st) != 0 {
		c.Close()
		return nil, errors.New("The desktop is already open on a monitor or in another viewer window. Close that first.")
	}
	return c, nil
}

const wake = `ps -A -o NAME | grep -q shizuku_server || { A=$(pm path moe.shizuku.privileged.api | head -1 | sed 's/package://;s|/base.apk||'); [ -n "$A" ] && $A/lib/arm64/libshizuku.so >/dev/null 2>&1; }; am start --display 0 -n app.op13.desktop/.MainActivity >/dev/null 2>&1`

func connect(w, h, dpi uint32, say func(string), gone func() bool) (net.Conn, error) {
	say("Looking for the phone…")
	serial, err := pickPhone()
	if err != nil {
		return nil, err
	}
	if c, err := dial(serial, w, h, dpi); c != nil || err != nil {
		return c, err
	}
	say("Starting DOP on the phone…")
	adb(serial, "shell", wake)
	for i := 0; i < 20 && !gone(); i++ {
		time.Sleep(time.Second)
		if c, err := dial(serial, w, h, dpi); c != nil || err != nil {
			return c, err
		}
	}
	return nil, errors.New("DOP did not answer. Open DOP on the phone and check that “Window control” works.")
}

// ---------- a minimal WebSocket ----------

type ws struct {
	c  net.Conn
	r  *bufio.Reader
	mu sync.Mutex
}

func upgrade(w http.ResponseWriter, r *http.Request) (*ws, error) {
	key := r.Header.Get("Sec-WebSocket-Key")
	hj, ok := w.(http.Hijacker)
	if key == "" || !ok || !strings.EqualFold(r.Header.Get("Upgrade"), "websocket") {
		http.Error(w, "websocket only", 400)
		return nil, errors.New("not a websocket")
	}
	c, rw, err := hj.Hijack()
	if err != nil {
		return nil, err
	}
	sum := sha1.Sum([]byte(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"))
	fmt.Fprintf(c, "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: %s\r\n\r\n", base64.StdEncoding.EncodeToString(sum[:]))
	return &ws{c: c, r: rw.Reader}, nil
}

func (s *ws) send(op byte, parts ...[]byte) error {
	n := 0
	for _, p := range parts {
		n += len(p)
	}
	h := []byte{0x80 | op}
	switch {
	case n < 126:
		h = append(h, byte(n))
	case n < 65536:
		h = append(h, 126, byte(n>>8), byte(n))
	default:
		h = append(h, 127)
		h = binary.BigEndian.AppendUint64(h, uint64(n))
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	b := net.Buffers(append([][]byte{h}, parts...))
	_, err := b.WriteTo(s.c)
	return err
}
func (s *ws) say(kind, text string) { b, _ := json.Marshal(map[string]string{"kind": kind, "text": text}); s.send(1, b) }

func (s *ws) read() (byte, []byte, error) {
	var msg []byte
	var kind byte
	for {
		h := make([]byte, 2)
		if _, err := io.ReadFull(s.r, h); err != nil {
			return 0, nil, err
		}
		op, n := h[0]&15, uint64(h[1]&127)
		if n == 126 {
			b := make([]byte, 2)
			if _, err := io.ReadFull(s.r, b); err != nil {
				return 0, nil, err
			}
			n = uint64(binary.BigEndian.Uint16(b))
		} else if n == 127 {
			b := make([]byte, 8)
			if _, err := io.ReadFull(s.r, b); err != nil {
				return 0, nil, err
			}
			n = binary.BigEndian.Uint64(b)
		}
		if h[1]&128 == 0 || n > 1<<20 || len(msg) > 1<<20 {
			return 0, nil, errors.New("bad frame")
		}
		mask := make([]byte, 4)
		if _, err := io.ReadFull(s.r, mask); err != nil {
			return 0, nil, err
		}
		data := make([]byte, n)
		if _, err := io.ReadFull(s.r, data); err != nil {
			return 0, nil, err
		}
		for i := range data {
			data[i] ^= mask[i&3]
		}
		switch op {
		case 8:
			return 0, nil, io.EOF
		case 9:
			s.send(10, data)
			continue
		case 10:
			continue
		}
		if op != 0 {
			kind = op
		}
		msg = append(msg, data...)
		if h[0]&128 != 0 {
			return kind, msg, nil
		}
	}
}

// ---------- one viewer ----------

func serve(s *ws) {
	defer s.c.Close()
	_, first, err := s.read()
	if err != nil {
		return
	}
	var want struct{ W, H, Dpi uint32 }
	if json.Unmarshal(first, &want) != nil || want.W < 640 || want.W > 3840 || want.H < 480 || want.H > 3840 {
		return
	}
	// Reading goes on from here, so that a closed window is noticed while the phone is still starting.
	input := make(chan []byte, 256)
	closed := make(chan struct{})
	go func() {
		defer close(closed)
		for {
			k, m, err := s.read()
			if err != nil {
				return
			}
			if k == 2 {
				select {
				case input <- m:
				default:
				}
			}
		}
	}()
	gone := func() bool {
		select {
		case <-closed:
			return true
		default:
			return false
		}
	}
	phone, err := connect(want.W, want.H, want.Dpi, func(t string) { s.say("status", t) }, gone)
	if err != nil {
		s.say("error", err.Error())
		<-closed
		return
	}
	defer phone.Close()
	for len(input) > 0 {
		<-input // clicks from before the picture appeared
	}
	s.say("open", "")
	go func() {
		for {
			select {
			case m := <-input:
				if _, err := phone.Write(m); err != nil {
					return
				}
			case <-closed:
				phone.Close()
				return
			}
		}
	}()
	r := bufio.NewReaderSize(phone, 1<<18)
	head := make([]byte, 4)
	for {
		if _, err := io.ReadFull(r, head); err != nil {
			break
		}
		n := int32(binary.BigEndian.Uint32(head))
		if n == -1 { // the desktop got another size in DOP Settings
			size := make([]byte, 8)
			if _, err := io.ReadFull(r, size); err != nil {
				break
			}
			if s.send(2, []byte{1}, size) != nil {
				return
			}
			continue
		}
		if n <= 0 || n > 50_000_000 {
			break
		}
		data := make([]byte, n)
		if _, err := io.ReadFull(r, data); err != nil {
			break
		}
		if s.send(2, []byte{0}, data) != nil {
			return
		}
	}
	s.say("error", "The connection to the phone ended.")
	<-closed
}

func main() {
	noBrowser := flag.Bool("no-browser", false, "print the address instead of opening a window")
	flag.Parse()
	adbPath = findADB()
	key := make([]byte, 16)
	rand.Read(key)
	secret := hex.EncodeToString(key)
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	host := l.Addr().String()
	var mu sync.Mutex
	open, last := 0, time.Now()
	mux := http.NewServeMux()
	guard := func(f http.HandlerFunc) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			o := r.Header.Get("Origin")
			if r.Host != host || o != "" && o != "http://"+host || r.URL.Query().Get("k") != secret {
				http.Error(w, "no", 403)
				return
			}
			f(w, r)
		}
	}
	mux.HandleFunc("/", guard(func(w http.ResponseWriter, r *http.Request) {
		b, _ := files.ReadFile("page.html")
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("Referrer-Policy", "no-referrer")
		w.Write([]byte(strings.ReplaceAll(string(b), "{{KEY}}", secret)))
	}))
	mux.HandleFunc("/icon.png", guard(func(w http.ResponseWriter, r *http.Request) { b, _ := files.ReadFile("icon.png"); w.Header().Set("Content-Type", "image/png"); w.Write(b) }))
	mux.HandleFunc("/ws", guard(func(w http.ResponseWriter, r *http.Request) {
		s, err := upgrade(w, r)
		if err != nil {
			return
		}
		mu.Lock()
		open++
		mu.Unlock()
		serve(s)
		mu.Lock()
		open--
		last = time.Now()
		mu.Unlock()
	}))
	go http.Serve(l, mux)
	url := "http://" + host + "/?k=" + secret
	if *noBrowser {
		fmt.Println(url)
		select {}
	}
	conf, err := os.UserConfigDir()
	if err != nil {
		conf = os.TempDir()
	}
	for _, b := range browsers() {
		path, err := exec.LookPath(b)
		if err != nil {
			continue
		}
		c := exec.Command(path, "--app="+url, "--user-data-dir="+filepath.Join(conf, "DOP Viewer"), "--window-size=1300,770", "--no-first-run", "--no-default-browser-check", "--autoplay-policy=no-user-gesture-required")
		if c.Start() == nil {
			c.Wait() // the window was closed
			return
		}
	}
	if err := openDefault(url); err != nil {
		fmt.Fprintln(os.Stderr, "Open this address in Chrome or Edge:", url)
	}
	for { // in a normal browser: stop once the page has been closed for a while
		time.Sleep(5 * time.Second)
		mu.Lock()
		stop := open == 0 && time.Since(last) > 60*time.Second
		mu.Unlock()
		if stop {
			return
		}
	}
}
