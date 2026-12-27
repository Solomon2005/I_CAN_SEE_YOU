package ru.taskflow.auth;

interface UserRepository {
  UserProfile create(String email, String hash, String fullName);
}
