package awgcore

import (
	"fmt"
	"strings"
	"sync"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/v3/device"
)

// The engine logs into a bounded ring buffer which the app drains
// periodically. This avoids calling back into the JVM from Go threads and
// keeps the last lines available for the in-app log viewer.

const logCapacity = 4000

type logEntry struct {
	seq  uint64
	line string
}

var (
	logMu      sync.Mutex
	logBuf     = make([]logEntry, 0, logCapacity)
	logSeq     uint64
	logVerbose = true
)

// SetVerbose toggles verbose engine logging.
func SetVerbose(v bool) {
	logMu.Lock()
	logVerbose = v
	logMu.Unlock()
}

func logf(level, tag, format string, args ...any) {
	msg := fmt.Sprintf(format, args...)
	ts := time.Now().Format("15:04:05.000")
	logMu.Lock()
	defer logMu.Unlock()
	if level == "D" && !logVerbose {
		return
	}
	logSeq++
	e := logEntry{seq: logSeq, line: ts + " " + level + " [" + tag + "] " + msg}
	if len(logBuf) == logCapacity {
		copy(logBuf, logBuf[1:])
		logBuf = logBuf[:logCapacity-1]
	}
	logBuf = append(logBuf, e)
}

// Logf records a line from outside the engine (e.g. the probe).
func Logf(level, tag, format string, args ...any) { logf(level, tag, format, args...) }

// NewLogger returns an engine logger writing into the ring buffer.
func NewLogger(tag string) *device.Logger {
	return &device.Logger{
		Verbosef: func(format string, args ...any) { logf("D", tag, format, args...) },
		Errorf:   func(format string, args ...any) { logf("E", tag, format, args...) },
	}
}

// DrainLog returns all lines newer than afterSeq, joined by '\n', and the
// sequence number of the newest line. Lines are not removed so several
// readers can follow the log independently.
func DrainLog(afterSeq uint64) (string, uint64) {
	logMu.Lock()
	defer logMu.Unlock()
	var sb strings.Builder
	last := afterSeq
	for _, e := range logBuf {
		if e.seq <= afterSeq {
			continue
		}
		sb.WriteString(e.line)
		sb.WriteByte('\n')
		last = e.seq
	}
	if last == afterSeq && logSeq > afterSeq && len(logBuf) == 0 {
		last = logSeq
	}
	return sb.String(), last
}
