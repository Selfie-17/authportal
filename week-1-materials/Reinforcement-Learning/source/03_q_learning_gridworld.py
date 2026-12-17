"""
Experiment 1C: Tabular Q-Learning on 4x4 Gridworld
Reinforcement Learning Laboratory (Week 1) — RGUKT Nuzvid (CSE E4)

Implements tabular Q-Learning with epsilon-greedy exploration:
    Q(s, a) <- Q(s, a) + alpha * [r + gamma * max_{a'} Q(s', a') - Q(s, a)]

Trains an agent over 400 episodes, prints training progress,
displays learned state values V(s) = max_a Q(s, a), and renders the optimal policy.
"""

import random
from typing import Dict, List, Tuple

State = Tuple[int, int]
ACTIONS = [0, 1, 2, 3]  # UP, RIGHT, DOWN, LEFT
ACTION_SYMBOLS = {0: " ^ ", 1: " > ", 2: " v ", 3: " < "}
DELTAS = {0: (-1, 0), 1: (0, 1), 2: (1, 0), 3: (0, -1)}


class GridworldMDP:
    def __init__(self, rows: int = 4, cols: int = 4):
        self.rows = rows
        self.cols = cols
        self.start: State = (0, 0)
        self.goal: State = (3, 3)
        self.hazard: State = (1, 3)
        self.walls = {(1, 1)}
        self.state: State = self.start

    def reset(self) -> State:
        self.state = self.start
        return self.state

    def step(self, action: int) -> Tuple[State, float, bool]:
        dr, dc = DELTAS[action]
        nr, nc = self.state[0] + dr, self.state[1] + dc
        if 0 <= nr < self.rows and 0 <= nc < self.cols and (nr, nc) not in self.walls:
            next_state = (nr, nc)
        else:
            next_state = self.state
        self.state = next_state
        if next_state == self.goal:
            return next_state, 10.0, True
        if next_state == self.hazard:
            return next_state, -10.0, True
        return next_state, -0.1, False


def train_q_learning(
    episodes: int = 400,
    alpha: float = 0.2,
    gamma: float = 0.95,
    epsilon_start: float = 1.0,
    epsilon_min: float = 0.05,
    epsilon_decay: float = 0.99,
    seed: int = 7,
) -> Tuple[GridworldMDP, Dict[State, List[float]]]:
    rng = random.Random(seed)
    env = GridworldMDP()
    q_table: Dict[State, List[float]] = {
        (r, c): [0.0, 0.0, 0.0, 0.0]
        for r in range(env.rows)
        for c in range(env.cols)
    }

    epsilon = epsilon_start
    recent_returns: List[float] = []

    for ep in range(1, episodes + 1):
        state = env.reset()
        ep_return = 0.0
        done = False
        steps = 0

        while not done and steps < 100:
            if rng.random() < epsilon:
                action = rng.choice(ACTIONS)
            else:
                q_vals = q_table[state]
                max_q = max(q_vals)
                best_actions = [a for a, q in enumerate(q_vals) if q == max_q]
                action = rng.choice(best_actions)

            next_state, reward, done = env.step(action)
            ep_return += reward

            best_next_q = 0.0 if done else max(q_table[next_state])
            td_target = reward + gamma * best_next_q
            td_error = td_target - q_table[state][action]
            q_table[state][action] += alpha * td_error

            state = next_state
            steps += 1

        recent_returns.append(ep_return)
        epsilon = max(epsilon_min, epsilon * epsilon_decay)

        if ep % 100 == 0:
            avg_ret = sum(recent_returns[-50:]) / len(recent_returns[-50:])
            print(f"Episode {ep:3d}/{episodes} | epsilon={epsilon:.3f} | avg_return(last 50)={avg_ret:+.3f}")

    return env, q_table


def display_results(env: GridworldMDP, q_table: Dict[State, List[float]]) -> None:
    print("\n=== Learned State-Value Function V(s) = max_a Q(s, a) ===")
    for r in range(env.rows):
        row_str = []
        for c in range(env.cols):
            s = (r, c)
            if s in env.walls:
                row_str.append("  #### ")
            elif s == env.goal:
                row_str.append("  GOAL ")
            elif s == env.hazard:
                row_str.append("  HAZD ")
            else:
                row_str.append(f"{max(q_table[s]):+6.2f} ")
        print("|" + "|".join(row_str) + "|")

    print("\n=== Derived Greedy Policy pi*(s) = argmax_a Q(s, a) ===")
    for r in range(env.rows):
        row_str = []
        for c in range(env.cols):
            s = (r, c)
            if s in env.walls:
                row_str.append(" # ")
            elif s == env.goal:
                row_str.append(" G ")
            elif s == env.hazard:
                row_str.append(" X ")
            else:
                best_a = max(ACTIONS, key=lambda a: q_table[s][a])
                row_str.append(ACTION_SYMBOLS[best_a])
        print("|" + "|".join(row_str) + "|")

    print("\nSample Q-values at Start State (0, 0):")
    for a, name in enumerate(["UP", "RIGHT", "DOWN", "LEFT"]):
        print(f"  Q((0,0), {name:5s}) = {q_table[(0, 0)][a]:+.4f}")


if __name__ == "__main__":
    print("Training Q-Learning Agent on 4x4 Gridworld...\n")
    env, q_table = train_q_learning()
    display_results(env, q_table)
