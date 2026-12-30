package com.eplaceapi.eplace_backend;



import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import org.springframework.transaction.annotation.Transactional;



import java.util.List;

import java.util.Optional;

import java.util.stream.Collectors;



@Service

@RequiredArgsConstructor

public class FriendshipServiceImpl implements FriendshipService {



    private final FriendshipRepository friendshipRepository;

    private final UserRepository userRepository;

    private final UserProfileRepository userProfileRepository;

    private final NotificationService notificationService;


    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }


    @Override

    @Transactional

    public void sendFriendRequest(Long requesterId, Long addresseeId) {

        if (requesterId.equals(addresseeId)) {

            throw new IllegalArgumentException("You cannot send a friend request to yourself.");

        }



        User requester = userRepository.findById(requesterId)

                .orElseThrow(() -> new RuntimeException("Requester user not found"));

        User addressee = userRepository.findById(addresseeId)

                .orElseThrow(() -> new RuntimeException("Addressee user not found"));



        Optional<Friendship> existing = friendshipRepository.findFriendshipBetween(requesterId, addresseeId);

        if (existing.isPresent()) {

            throw new IllegalStateException("A friendship relationship or request already exists.");

        }



        Friendship friendship = Friendship.builder()

                .requester(requester)

                .addressee(addressee)

                .status(FriendshipStatus.PENDING)

                .build();



        friendshipRepository.save(friendship);

        String requesterName = (requester.getUsername() != null && !requester.getUsername().trim().isEmpty())
                ? requester.getUsername().trim()
                : "Someone";

        notificationService.sendFriendRequestNotification(
                addresseeId,
                requesterId,
                "New Friend Request",
                requesterName + " sent you a friend request!"
        );



        notificationService.sendFriendRequestNotification(
                addresseeId,                                        // recipient userId
                requesterId,                                        // senderId (persisted on Notification!)
                "New Friend Request",
                requesterName + " sent you a friend request!"
        );

    }



    @Override

    @Transactional

    public void cancelFriendRequest(Long requesterId, Long addresseeId) {

        Friendship friendship = friendshipRepository.findFriendshipBetween(requesterId, addresseeId)

                .orElseThrow(() -> new RuntimeException("Pending friend request not found."));



        if (!friendship.getRequester().getId().equals(requesterId)) {

            throw new SecurityException("Only the requester can cancel this sent request.");

        }



        if (friendship.getStatus() != FriendshipStatus.PENDING) {

            throw new IllegalStateException("Cannot cancel a request that is no longer pending.");

        }



        friendshipRepository.delete(friendship);

    }



    @Override

    @Transactional

    public void respondToFriendRequest(Long userId, Long friendshipId, boolean accept) {

        Friendship friendship = friendshipRepository.findById(friendshipId)

                .orElseThrow(() -> new RuntimeException("Friendship request not found"));



        if (!friendship.getAddressee().getId().equals(userId)) {

            throw new SecurityException("Unauthorized action on friend request.");

        }



        if (accept) {

            friendship.setStatus(FriendshipStatus.ACCEPTED);

            friendshipRepository.save(friendship);





            notificationService.sendNotificationToUser(
                    friendship.getRequester().getId(),
                    userId,
                    "Friend Request Accepted! 🎉",
                    friendship.getAddressee().getUsername() + " accepted your friend request."
            );

        } else {

            friendship.setStatus(FriendshipStatus.DECLINED);

            friendshipRepository.delete(friendship);

        }

    }



    @Override

    @Transactional(readOnly = true)

    public FriendshipOverviewDTO getFriendshipOverview(Long userId) {



        List<FriendDTO> friends = friendshipRepository.findAllAcceptedFriends(userId).stream()

                .map(f -> {

                    User other = f.getRequester().getId().equals(userId) ? f.getAddressee() : f.getRequester();

                    UserProfile profile = userProfileRepository.findByUserId(other.getId()).orElse(null);

                    return FriendDTO.builder()

                            .id(f.getId())

                            .userId(other.getId())

                            .username(other.getUsername())

                            .email(other.getEmail())

                            .location(profile != null && profile.getLocation() != null ? profile.getLocation() : "Nairobi, Kenya")

                            .profilePictureUrl(profile != null ? profile.getProfilePictureUrl() : null)

                            .efootballStrength(profile != null ? profile.getEfootballStrength() : 3000)

                            .isOnline(true)

                            .build();

                }).collect(Collectors.toList());





        List<FriendDTO> pendingSent = friendshipRepository.findByRequesterIdAndStatus(userId, FriendshipStatus.PENDING)

                .stream()

                .map(f -> {

                    UserProfile profile = userProfileRepository.findByUserId(f.getAddressee().getId()).orElse(null);

                    return FriendDTO.builder()

                            .id(f.getId())

                            .userId(f.getAddressee().getId())

                            .username(f.getAddressee().getUsername())

                            .email(f.getAddressee().getEmail())

                            .location(profile != null && profile.getLocation() != null ? profile.getLocation() : "Nairobi, Kenya")

                            .profilePictureUrl(profile != null ? profile.getProfilePictureUrl() : null)

                            .efootballStrength(profile != null ? profile.getEfootballStrength() : 3000)

                            .timeAgo("Recently")

                            .build();

                })

                .collect(Collectors.toList());





        List<FriendDTO> received = friendshipRepository.findByAddresseeIdAndStatus(userId, FriendshipStatus.PENDING)

                .stream()

                .map(f -> {

                    UserProfile profile = userProfileRepository.findByUserId(f.getRequester().getId()).orElse(null);

                    return FriendDTO.builder()

                            .id(f.getId())

                            .userId(f.getRequester().getId())

                            .username(f.getRequester().getUsername())

                            .email(f.getRequester().getEmail())

                            .location(profile != null && profile.getLocation() != null ? profile.getLocation() : "Nairobi, Kenya")

                            .profilePictureUrl(profile != null ? profile.getProfilePictureUrl() : null)

                            .efootballStrength(profile != null ? profile.getEfootballStrength() : 3000)

                            .timeAgo("Recently")

                            .build();

                })

                .collect(Collectors.toList());





        List<FriendDTO> suggestions = userRepository.findAll().stream()

                .filter(u -> !u.getId().equals(userId))

                .filter(u -> friendshipRepository.findFriendshipBetween(userId, u.getId()).isEmpty())

                .limit(5)

                .map(u -> {

                    UserProfile profile = userProfileRepository.findByUserId(u.getId()).orElse(null);

                    return FriendDTO.builder()

                            .userId(u.getId())

                            .username(u.getUsername())

                            .email(u.getEmail())

                            .location(profile != null && profile.getLocation() != null ? profile.getLocation() : "Nairobi, Kenya")

                            .profilePictureUrl(profile != null ? profile.getProfilePictureUrl() : null)

                            .efootballStrength(profile != null ? profile.getEfootballStrength() : 3000)

                            .build();

                })

                .collect(Collectors.toList());



        return FriendshipOverviewDTO.builder()

                .friends(friends)

                .pendingSent(pendingSent)

                .receivedRequests(received)

                .suggestions(suggestions)

                .build();

    }



    @Override

    public void notifyFriendsOnLeagueEvent(Long userId, String leagueTitle, boolean isCreated) {

        User user = userRepository.findById(userId).orElse(null);

        if (user == null) return;



        List<Friendship> friends = friendshipRepository.findAllAcceptedFriends(userId);

        String action = isCreated ? "created a new league" : "joined the league";

        String title = isCreated ? "Friend League Alert " : "League Joined!";



        for (Friendship f : friends) {

            Long friendId = f.getRequester().getId().equals(userId) ? f.getAddressee().getId() : f.getRequester().getId();

            notificationService.sendNotificationToUser(
                    friendId,
                    userId,
                    title,
                    user.getUsername() + " just " + action + " '" + leagueTitle + "'. Check it out!"
            );

        }

    }

}