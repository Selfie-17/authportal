"""
Experiment 1B: Basic Gridworld Environment (MDP Formulation)
Reinforcement Learning Laboratory (Week 1) — RGUKT Nuzvid (CSE E4)

Implements a 4x4 Gridworld Markov Decision Process (MDP):
- Start state : (0, 0)
- Goal state  : (3, 3) with reward +10.0 (terminal)
- Hazard cell : (1, 3) with reward -10.0 (terminal)
- Wall cell   : (1, 1) (impassable; agent bounces back)
- Step cost   : -0.1 per non-terminal transition
"""

from typing import Dict, List, Tuple

State = Tuple[int, int]
ACTIONS: Dict[int, str] = {0: "UP", 1: "RIGHT", 2: "DOWN", 3: "LEFT"}
DELTAS: Dict[int, Tuple[int, int]] = {0: (-1, 0), 1: (0, 1), 2: (1, 0), 3: (0, -1)}


class GridworldEnv:
    """4x4 deterministic Gridworld MDP."""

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

    def is_terminal(self, state: State) -> bool:
        return state == self.goal or state == self.hazard

    def step(self, action: int) -> Tuple[State, float, bool]:
        if action not in ACTIONS:
            raise ValueError(f"Invalid action: {action}")
        if self.is_terminal(self.state):
            return self.state, 0.0, True

        dr, dc = DELTAS[action]
        nr, nc = self.state[0] + dr, self.state[1] + dc

        if 0 <= nr < self.rows and 0 <= nc < self.cols and (nr, nc) not in self.walls:
            next_state = (nr, nc)
        else:
            next_state = self.state  # Hit boundary or wall

        self.state = next_state
        if next_state == self.goal:
            return next_state, 10.0, True
        if next_state == self.hazard:
            return next_state, -10.0, True
        return next_state, -0.1, False

    def render(self) -> str:
        lines: List[str] = []
        for r in range(self.rows):
            row_cells = []
            for c in range(self.cols):
                pos = (r, c)
                if pos == self.state:
                    row_cells.append(" A ")
                elif pos == self.goal:
                    row_cells.append(" G ")
                elif pos == self.hazard:
                    row_cells.append(" X ")
                elif pos in self.walls:
                    row_cells.append(" # ")
                else:
                    row_cells.append(" . ")
            lines.append("|" + "|".join(row_cells) + "|")
        return "\n".join(lines)


if __name__ == "__main__":
    env = GridworldEnv()
    state = env.reset()
    print("Initial Gridworld Layout (A=Agent, G=Goal, X=Hazard, #=Wall):")
    print(env.render())

    # Sample trajectory: RIGHT, RIGHT, DOWN, DOWN, DOWN, RIGHT
    sample_actions = [1, 1, 2, 2, 2, 1]
    total_reward = 0.0
    print("\nExecuting sample trajectory:")
    for step_idx, act in enumerate(sample_actions, start=1):
        next_s, reward, done = env.step(act)
        total_reward += reward
        print(f"Step {step_idx}: Action={ACTIONS[act]:5s} -> State={next_s}, Reward={reward:+5.1f}, Done={done}")
        if done:
            break

    print("\nFinal Gridworld State:")
    print(env.render())
    print(f"Total Trajectory Reward: {total_reward:+.2f}")
