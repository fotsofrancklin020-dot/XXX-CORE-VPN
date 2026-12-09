package session

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/hex"
	"errors"
	"sync"
	"time"
)

var (
	ErrInvalidToken = errors.New("invalid authentication token")
	ErrSessionNotFound = errors.New("session not found")
	ErrSessionExpired = errors.New("session expired")
)

type Session struct {
	ID        string
	CreatedAt time.Time
	LastSeen  time.Time
}

type Manager struct {
	mu       sync.Mutex
	sessions map[string]*Session
	token    string
	lifetime time.Duration
}

func NewManager(token string, lifetime time.Duration) (*Manager, error) {
	if token == "" {
		return nil, ErrInvalidToken
	}
	if lifetime <= 0 {
		return nil, errors.New("session lifetime must be positive")
	}
	return &Manager{sessions: make(map[string]*Session), token: token, lifetime: lifetime}, nil
}

func newSessionID() (string, error) {
	var id [16]byte
	if _, err := rand.Read(id[:]); err != nil {
		return "", err
	}
	return hex.EncodeToString(id[:]), nil
}

func (m *Manager) Authenticate(token string) (*Session, error) {
	if len(token) != len(m.token) || subtle.ConstantTimeCompare([]byte(token), []byte(m.token)) != 1 {
		return nil, ErrInvalidToken
	}
	id, err := newSessionID()
	if err != nil {
		return nil, err
	}
	now := time.Now()
	s := &Session{ID: id, CreatedAt: now, LastSeen: now}
	m.mu.Lock()
	m.sessions[id] = s
	m.mu.Unlock()
	return s, nil
}

func (m *Manager) KeepAlive(id string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	s, ok := m.sessions[id]
	if !ok {
		return ErrSessionNotFound
	}
	if time.Since(s.LastSeen) > m.lifetime {
		delete(m.sessions, id)
		return ErrSessionExpired
	}
	s.LastSeen = time.Now()
	return nil
}

func (m *Manager) Close(id string) {
	m.mu.Lock()
	delete(m.sessions, id)
	m.mu.Unlock()
}

func (m *Manager) ActiveCount() int {
	m.mu.Lock()
	defer m.mu.Unlock()
	return len(m.sessions)
}

func (m *Manager) CleanupExpired() int {
	now := time.Now()
	removed := 0
	m.mu.Lock()
	defer m.mu.Unlock()
	for id, s := range m.sessions {
		if now.Sub(s.LastSeen) > m.lifetime {
			delete(m.sessions, id)
			removed++
		}
	}
	return removed
}
