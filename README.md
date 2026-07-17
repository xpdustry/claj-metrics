# CLaJ Metrics
For now this is an idea repo.

The goal is to aggregate data from public CLaJ nodes into Grafana dashboards and a public API. <br>
To achieve this, the plan is to create a CLaJ plugin collecting events and transmitting them to an endpoint, and assigning an API key to each public node.

The dashboard would feature two views: one for the node owner, displaying all rooms, client information, and specific node details. <br>
And a public view showing server load, availability, and other non-sensitive information.

Furthermore, a public API to allows programs to retrieve this same data in JSON format. <br>
Giving ability to automate things, like connect to another node when one is full, or idk.

---

But for now, this only mirrors the public CLaJ nodes list for availability reasons. <br>
Data available at: https://claj.xpdustry.com/nodes

