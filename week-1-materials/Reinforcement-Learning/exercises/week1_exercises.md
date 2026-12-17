# Week 1 Practice Exercises — Reinforcement Learning Laboratory

1. **Discount Factor Sensitivity (`01_agent_environment.py`)**  
   Run `01_agent_environment.py` with $\gamma \in \{0.5, 0.9, 0.99\}$ and $\epsilon \in \{0.0, 0.25, 0.5\}$. Record the number of steps, total reward, and discounted return in a table and explain how $\gamma$ and $\epsilon$ affect the episode outcome.

2. **Gridworld Layout Modification (`02_gridworld_env.py`)**  
   Add a second hazard cell at `(2, 1)` with reward `-10.0` and a second wall at `(2, 2)`. Test a manual trajectory from `(0, 0)` to `(3, 3)` and verify that wall collisions bounce the agent back to its previous cell with `-0.1` step penalty.

3. **Q-Learning Hyperparameter Study (`03_q_learning_gridworld.py`)**  
   Modify `train_q_learning(...)` to compare:
   - Learning rate $\alpha \in \{0.05, 0.2, 0.8\}$
   - Discount factor $\gamma \in \{0.5, 0.95\}$
   - Episode counts $100$ vs. $400$ vs. $1000$  
   Report the learned `V(s)` grid, greedy policy `pi*(s)`, and average return over the last 50 episodes for each configuration.

4. **Stochastic Transitions (Extension Challenge)**  
   Extend `GridworldMDP.step(action)` so that with probability $0.8$ the agent moves in the intended direction, and with probability $0.1$ each it slips to a perpendicular direction. Observe how the optimal policy changes near the hazard cell `(1, 3)`.
