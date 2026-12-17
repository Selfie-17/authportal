"""
Experiment 1A: Simple Agent–Environment Interaction Loop
Reinforcement Learning Laboratory (Week 1) — RGUKT Nuzvid (CSE E4)

Demonstrates the fundamental RL feedback loop:
    State (s_t) -> Agent selects Action (a_t) -> Environment transitions to (s_{t+1})
    and returns Reward (r_t) + done flag.

Environment: 1D Corridor (positions 0 to 4, goal at position 4).
"""

import random


class CorridorEnvironment:
    """Simple 1D deterministic corridor environment."""

    def __init__(self, length: int = 5):
        if length < 2:
            raise ValueError("Corridor length must be at least 2.")
        self.length = length
        self.goal = length - 1
        self.state = 0

    def reset(self) -> int:
        """Reset agent to start position (state 0)."""
        self.state = 0
        return self.state

    def step(self, action: int) -> tuple[int, float, bool]:
        """
        Execute action: 0 = Move Left, 1 = Move Right.
        Returns (next_state, reward, done).
        """
        if action not in (0, 1):
            raise ValueError(f"Invalid action {action}. Expected 0 (Left) or 1 (Right).")

        if action == 1:
            self.state = min(self.goal, self.state + 1)
        else:
            self.state = max(0, self.state - 1)

        done = self.state == self.goal
        reward = 10.0 if done else -1.0
        return self.state, reward, done


def select_epsilon_greedy(state: int, epsilon: float, rng: random.Random) -> int:
    """With probability epsilon explore randomly; otherwise move Right toward goal."""
    if rng.random() < epsilon:
        return rng.choice([0, 1])
    return 1  # Heuristic greedy move right


def run_episode(env: CorridorEnvironment, epsilon: float = 0.25, gamma: float = 0.9, seed: int = 42) -> None:
    rng = random.Random(seed)
    state = env.reset()
    total_reward = 0.0
    discounted_return = 0.0
    step_num = 0
    done = False

    print(f"=== Episode Start (epsilon={epsilon}, gamma={gamma}) ===")
    print(f"Initial State: {state}, Goal State: {env.goal}\n")

    while not done and step_num < 30:
        action = select_epsilon_greedy(state, epsilon, rng)
        action_name = "RIGHT" if action == 1 else "LEFT"
        next_state, reward, done = env.step(action)

        total_reward += reward
        discounted_return += (gamma ** step_num) * reward

        print(
            f"Step {step_num + 1:2d}: state={state} -> action={action_name:5s} "
            f"-> next_state={next_state}, reward={reward:+5.1f}, done={done}"
        )
        state = next_state
        step_num += 1

    print("\n=== Episode Summary ===")
    print(f"Steps taken       : {step_num}")
    print(f"Total Reward      : {total_reward:+.2f}")
    print(f"Discounted Return : {discounted_return:+.4f}")


if __name__ == "__main__":
    corridor = CorridorEnvironment(length=5)
    run_episode(corridor, epsilon=0.25, gamma=0.9, seed=42)
